import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.zip.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

/** One-time import of the provided SEC workbook, without starting or deploying the backend. */
class ImportLocalEmployees {
    record Employee(String number, String name, String card, String department) {}
    static String key(String value) { return value.toLowerCase(Locale.ROOT); }
    static void require(boolean ok, String message) { if (!ok) throw new IllegalArgumentException(message); }

    public static void main(String[] args) {
        try { run(Path.of(args[0]), Path.of(args[1]),args.length>2 && "--card-format-only".equals(args[2])); }
        catch (Exception failure) {
            System.err.println("IMPORT FAILED (no success confirmed): " + failure.getClass().getSimpleName());
            if (failure instanceof IllegalArgumentException) System.err.println(failure.getMessage());
            else if (failure instanceof SQLException sql) System.err.println("Database SQLSTATE: " + sql.getSQLState());
            else System.err.println("Check file access, Java 21, and LOCAL PostgreSQL availability.");
            System.exit(1);
        }
    }

    static void run(Path workbook, Path environment,boolean cardFormatOnly) throws Exception {
        Map<String,String> settings = new HashMap<>();
        for (String line : Files.readAllLines(environment)) {
            if (!line.matches("[A-Za-z_][A-Za-z0-9_]*=.*")) continue;
            int split = line.indexOf('=');
            String value = line.substring(split + 1).trim();
            if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'")))) value = value.substring(1, value.length() - 1);
            settings.put(line.substring(0, split), value);
        }
        require("local".equals(settings.get("APP_ENV")), "Only APP_ENV=local is permitted");
        String url = settings.getOrDefault("DB_URL", "");
        require(url.matches("jdbc:postgresql://(localhost|127\\.0\\.0\\.1):5432/bus_tracking"),
                "Refusing a database other than the approved LOCAL bus_tracking database");
        require(settings.containsKey("DB_USERNAME") && settings.containsKey("DB_PASSWORD"), "Missing LOCAL database credentials");
        List<Employee> employees = read(workbook);
        System.out.println("Validated source employees: " + employees.size());
        Properties properties = new Properties();
        properties.setProperty("user", settings.get("DB_USERNAME"));
        properties.setProperty("password", settings.get("DB_PASSWORD"));
        properties.setProperty("connectTimeout", "10");
        properties.setProperty("socketTimeout", "120");
        int created, updated, matched;
        try (Connection connection = DriverManager.getConnection(url, properties)) {
            connection.setAutoCommit(false);
            try (Statement sql = connection.createStatement()) {
                sql.execute("SET LOCAL lock_timeout='10s'");
                sql.execute("SET LOCAL statement_timeout='120s'");
                sql.execute("LOCK TABLE employee IN ACCESS EXCLUSIVE MODE");
                require(count(sql, "select count(*) from (select lower(employee_no) from employee group by lower(employee_no) having count(*)>1) x") == 0,
                        "Existing duplicate employee numbers require reconciliation");
                require(count(sql, "select count(*) from (select lower(card_sn) from employee group by lower(card_sn) having count(*)>1) x") == 0,
                        "Existing duplicate card serials require reconciliation");
                sql.execute("create temporary table sec_import (employee_no text primary key,name text,card_sn text unique,department text) on commit drop");
                try (PreparedStatement insert = connection.prepareStatement("insert into sec_import values (?,?,?,?)")) {
                    for (Employee employee : employees) {
                        insert.setString(1,employee.number()); insert.setString(2,employee.name());
                        insert.setString(3,employee.card()); insert.setString(4,employee.department()); insert.addBatch();
                    }
                    insert.executeBatch();
                }
                require(count(sql, "select count(*) from sec_import s join employee e on lower(s.card_sn)=lower(e.card_sn) where lower(s.employee_no)<>lower(e.employee_no)") == 0,
                        "A source card belongs to another employee; transaction rolled back");
                if(cardFormatOnly) {
                    int changed=sql.executeUpdate("""
                        update employee e set card_sn_format='DECIMAL',updated_at=now()
                        from sec_import s where e.employee_no=s.employee_no and e.card_sn=s.card_sn
                          and e.card_sn_format<>'DECIMAL'
                        """);
                    if(changed>0) sql.executeUpdate("update bus set configuration_version=configuration_version+1");
                    verifyCardIdentities(connection);
                    connection.commit();
                    System.out.println("COMMITTED verified decimal card formats: "+changed);
                    return;
                }
                // Preserve full department text. These changes are transactional and match V16.
                sql.execute("alter table employee alter column department type varchar(255)");
                sql.execute("alter table boarding_event alter column employee_department_snapshot type varchar(255)");
                updated = sql.executeUpdate("""
                    update employee e set name=s.name,card_sn=s.card_sn,card_sn_format='DECIMAL',department=coalesce(s.department,e.department),updated_at=now()
                    from sec_import s where lower(e.employee_no)=lower(s.employee_no)
                    and (e.card_sn_format<>'DECIMAL' or e.name is distinct from s.name or e.card_sn is distinct from s.card_sn
                      or e.department is distinct from coalesce(s.department,e.department))
                    """);
                created = sql.executeUpdate("""
                    insert into employee(id,employee_no,name,card_sn,department,active,card_sn_format)
                    select gen_random_uuid(),s.employee_no,s.name,s.card_sn,coalesce(s.department,'Unassigned'),true,'DECIMAL'
                    from sec_import s where not exists(select 1 from employee e where lower(e.employee_no)=lower(s.employee_no))
                    """);
                if (created + updated > 0) sql.executeUpdate("update bus set configuration_version=configuration_version+1,permission_version=permission_version+1,updated_at=now()");
                matched = count(sql, """
                    select count(*) from sec_import s join employee e on lower(e.employee_no)=lower(s.employee_no)
                    where e.name=s.name and e.card_sn=s.card_sn and (s.department is null or e.department=s.department)
                    """);
                require(matched == employees.size(), "Final data comparison failed; transaction rolled back");
                verifyCardIdentities(connection);
                connection.commit();
            } catch (Exception failure) {
                try { connection.rollback(); } catch (SQLException ignored) {}
                throw failure;
            }
        }
        System.out.printf("COMMITTED to LOCAL: created=%d, updated=%d, unchanged=%d, verified=%d%n",
                created, updated, matched - created - updated, matched);
    }

    static void verifyCardIdentities(Connection connection) throws SQLException {
        Set<String> identities=new HashSet<>();
        try(var statement=connection.createStatement();var rows=statement.executeQuery("select card_sn,card_sn_format from employee")) {
            while(rows.next()) {
                String card=rows.getString(1);
                String identity;
                if("DECIMAL".equals(rows.getString(2))) {
                    identity="NUMBER:"+new java.math.BigInteger(card);
                } else if(card.matches("(?i)([0-9a-f]{8}|[0-9a-f]{10}|[0-9a-f]{14}|[0-9a-f]{20})")) {
                    byte[] bytes=java.util.HexFormat.of().parseHex(card);
                    if(bytes.length!=5) for(int i=0;i<bytes.length/2;i++) {
                        byte value=bytes[i];bytes[i]=bytes[bytes.length-1-i];bytes[bytes.length-1-i]=value;
                    }
                    identity="NUMBER:"+new java.math.BigInteger(1,bytes);
                } else identity="HEX:"+card.toUpperCase(Locale.ROOT);
                require(identities.add(identity),"Duplicate card identity after decimal matching; transaction rolled back");
            }
        }
    }
    static int count(Statement statement, String query) throws SQLException {
        try (ResultSet result = statement.executeQuery(query)) { result.next(); return result.getInt(1); }
    }

    static Document xml(ZipFile zip, String entry) throws Exception {
        require(zip.getEntry(entry) != null, "Missing workbook part: " + entry);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (InputStream input = zip.getInputStream(zip.getEntry(entry))) { return factory.newDocumentBuilder().parse(input); }
    }

    static String texts(Element element) {
        StringBuilder value = new StringBuilder();
        NodeList texts = element.getElementsByTagName("t");
        for (int i=0; i<texts.getLength(); i++) value.append(texts.item(i).getTextContent());
        return value.toString();
    }

    static List<Employee> read(Path path) throws Exception {
        require(Files.size(path) <= 20 * 1024 * 1024, "Workbook exceeds size limit");
        List<Employee> result = new ArrayList<>();
        Set<String> numbers = new HashSet<>(), cards = new HashSet<>();
        try (ZipFile zip = new ZipFile(path.toFile())) {
            List<String> strings = new ArrayList<>();
            if (zip.getEntry("xl/sharedStrings.xml") != null) {
                NodeList entries = xml(zip,"xl/sharedStrings.xml").getElementsByTagName("si");
                for (int i=0;i<entries.getLength();i++) strings.add(texts((Element)entries.item(i)));
            }
            Map<String,String> relationships = new HashMap<>();
            NodeList rels = xml(zip,"xl/_rels/workbook.xml.rels").getElementsByTagName("Relationship");
            for (int i=0;i<rels.getLength();i++) {
                Element rel = (Element)rels.item(i);
                String target = rel.getAttribute("Target");
                relationships.put(rel.getAttribute("Id"), target.startsWith("/") ? target.substring(1) : "xl/"+target);
            }
            NodeList sheets = xml(zip,"xl/workbook.xml").getElementsByTagName("sheet");
            Set<String> found = new HashSet<>();
            for (int i=0;i<sheets.getLength();i++) {
                Element sheet = (Element)sheets.item(i);
                String name = sheet.getAttribute("name");
                if (!Set.of("CHINA","TAIWAN").contains(name)) continue;
                found.add(name);
                NodeList rows = xml(zip,relationships.get(sheet.getAttribute("r:id"))).getElementsByTagName("row");
                boolean header = false;
                for (int j=0;j<rows.getLength();j++) {
                    Element row = (Element)rows.item(j);
                    String[] values = {"","","","","",""};
                    NodeList cells = row.getElementsByTagName("c");
                    for (int k=0;k<cells.getLength();k++) {
                        Element cell = (Element)cells.item(k);
                        String column = cell.getAttribute("r").replaceAll("[0-9]", "");
                        if (column.length()!=1 || column.charAt(0)<'A' || column.charAt(0)>'F') continue;
                        require(cell.getElementsByTagName("f").getLength()==0, "Formula cell in source workbook");
                        int index = column.charAt(0)-'A';
                        String type = cell.getAttribute("t");
                        NodeList raw = cell.getElementsByTagName("v");
                        String value = raw.getLength()==0 ? "" : raw.item(0).getTextContent();
                        if (type.equals("s")) value = strings.get(Integer.parseInt(value));
                        else if (type.equals("inlineStr")) value = texts(cell);
                        else if (!value.isEmpty() && (index==2 || index==3)) {
                            require(type.isEmpty() || type.equals("n"), "Unsupported identifier cell type");
                            value = new BigDecimal(value).toBigIntegerExact().toString();
                            require(value.matches("[0-9]{1,15}"), "Numeric identifier precision is uncertain");
                        }
                        values[index]=value.trim();
                    }
                    if (Arrays.stream(values).allMatch(String::isEmpty)) continue;
                    if (!header) {
                        require(Arrays.equals(values,new String[]{"English Name","Chinese Name","ID","Mã chìm","Project","Department"}), "Unexpected headers in " + name);
                        header=true; continue;
                    }
                    String employeeName=values[1].isEmpty()?values[0]:values[1];
                    require(!values[2].isEmpty() && values[2].length()<=50 && !values[3].isEmpty() && values[3].length()<=100
                            && !employeeName.isEmpty() && employeeName.length()<=100 && values[5].length()<=255,
                            "Invalid data in " + name + " row " + row.getAttribute("r"));
                    require(numbers.add(key(values[2])) && cards.add(key(values[3])), "Duplicate employee number or card in workbook");
                    require(values[3].matches("[0-9]{1,25}"),"Card serial must be decimal");
                    values[3]=new java.math.BigInteger(values[3]).toString();
                    result.add(new Employee(values[2],employeeName,values[3],values[5].isEmpty()?null:values[5]));
                }
                require(header, "Missing header in " + name);
            }
            require(found.size()==2 && !result.isEmpty() && result.size()<=100000, "Expected nonempty CHINA and TAIWAN sheets");
        }
        return result;
    }
}
