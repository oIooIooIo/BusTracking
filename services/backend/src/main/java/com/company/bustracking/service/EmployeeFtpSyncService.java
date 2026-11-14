package com.company.bustracking.service;

import java.io.IOException;
import java.security.*;
import java.sql.Timestamp;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EmployeeFtpSyncService {
    private static final Logger log = LoggerFactory.getLogger(EmployeeFtpSyncService.class);
    private final EmployeeFtpSource source;
    private final EmployeeImportService importer;
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;

    public EmployeeFtpSyncService(EmployeeFtpSource source, EmployeeImportService importer,
            JdbcTemplate db, PlatformTransactionManager manager) {
        this.source = source;
        this.importer = importer;
        this.db = db;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setTimeout(120);
    }

    public EmployeeImportService.Result sync(EmployeeFtpSource.Settings settings, EmployeeExcelReader.Mapping mapping)
            throws IOException {
        UUID run = UUID.randomUUID();
        try {
            db.update("insert into employee_sync_run(id,source_id,status) values (?,?,'RUNNING')", run, settings.sourceId());
            var file = source.download(settings);
            String hash = sha256(file.bytes());
            var result = transaction.execute(status -> {
                db.execute("SET LOCAL lock_timeout = '5s'");
                // Serialize freshness checks and employee updates across concurrent sync runs.
                db.execute("LOCK TABLE employee_sync_state IN SHARE ROW EXCLUSIVE MODE");
                var previous = db.queryForList("select remote_modified,content_sha256 from employee_sync_state where source_id=?", settings.sourceId());
                if (!previous.isEmpty()) {
                    var modified = ((Timestamp) previous.getFirst().get("remote_modified")).toInstant();
                    if (file.modified().isBefore(modified)) throw new IllegalArgumentException("FTP file is older than the last imported file");
                    if (file.modified().equals(modified) && !hash.equals(previous.getFirst().get("content_sha256")))
                        throw new IllegalArgumentException("FTP contents changed without a newer modification time");
                }
                var imported = importer.importWorkbook(file.bytes(), mapping, false);
                db.update("""
                    insert into employee_sync_state(source_id,remote_modified,content_sha256,filename)
                    values (?,?,?,?) on conflict(source_id) do update set
                    remote_modified=excluded.remote_modified,content_sha256=excluded.content_sha256,
                    filename=excluded.filename,synced_at=now()
                    """, settings.sourceId(), Timestamp.from(file.modified()), hash, file.filename());
                db.update("""
                    update employee_sync_run set status='SUCCESS',finished_at=now(),created_count=?,updated_count=?,unchanged_count=?
                    where id=?
                    """, imported.created(), imported.updated(), imported.unchanged(), run);
                return imported;
            });
            log.info("Employee sync run {} completed: created={}, updated={}, unchanged={}", run,
                    result.created(), result.updated(), result.unchanged());
            return result;
        } catch (IOException | RuntimeException exception) {
            String code = exception instanceof IOException ? "FTP_DOWNLOAD_FAILED"
                    : exception instanceof IllegalArgumentException ? "VALIDATION_FAILED" : "DATABASE_FAILED";
            try {
                db.update("update employee_sync_run set status='FAILED',finished_at=now(),error_code=? where id=?", code, run);
            } catch (RuntimeException auditFailure) {
                log.error("Employee sync run {} could not persist failure status", run);
            }
            // Do not log exception bodies: remote server replies can contain private data.
            log.warn("Employee sync run {} failed ({})", run, code);
            throw exception;
        }
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
