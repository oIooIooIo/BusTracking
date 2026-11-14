package com.company.bustracking.service;

import java.io.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import org.apache.commons.net.ftp.*;
import org.springframework.stereotype.Component;

@Component
public class EmployeeFtpSource {
    public enum Protocol { FTP, FTPS_EXPLICIT, FTPS_IMPLICIT }
    public record Settings(String sourceId, Protocol protocol, String host, int port, String username,
                           String password, String directory, String filenameRegex,
                           Duration minimumAge, Duration maximumAge) {
        public Settings {
            for (String value : new String[]{sourceId, host, username, password, directory, filenameRegex})
                if (value == null || value.isBlank() || value.contains("\r") || value.contains("\n"))
                    throw new IllegalArgumentException("FTP settings must be nonblank and contain no newlines");
            if (sourceId.length() > 100 || protocol == null || port < 1 || port > 65535
                    || minimumAge == null || minimumAge.isNegative() || maximumAge == null
                    || maximumAge.compareTo(minimumAge) <= 0)
                throw new IllegalArgumentException("Invalid FTP protocol, port, source ID or file age limits");
            Pattern.compile(filenameRegex);
        }
        @Override public String toString() { return "Employee FTP settings [redacted]"; }
    }
    public record Download(String filename, Instant modified, byte[] bytes) {}

    public Download download(Settings settings) throws IOException {
        FTPClient client;
        if (settings.protocol() == Protocol.FTP) client = new FTPClient();
        else {
            FTPSClient secure = new FTPSClient(settings.protocol() == Protocol.FTPS_IMPLICIT);
            secure.setEndpointCheckingEnabled(true);
            secure.setTrustManager(null); // JVM trust store, including company CA if installed.
            client = secure;
        }
        client.setConnectTimeout(15_000);
        client.setDefaultTimeout(30_000);
        client.setDataTimeout(Duration.ofSeconds(30));
        client.setControlEncoding("UTF-8");
        try {
            client.connect(settings.host(), settings.port());
            require(FTPReply.isPositiveCompletion(client.getReplyCode()), "FTP connection rejected");
            client.setSoTimeout(30_000);
            require(client.login(settings.username(), settings.password()), "FTP login rejected");
            if (client instanceof FTPSClient secure) {
                secure.execPBSZ(0);
                secure.execPROT("P");
            }
            client.enterLocalPassiveMode();
            require(client.setFileType(FTP.BINARY_FILE_TYPE), "FTP binary mode rejected");
            require(client.changeWorkingDirectory(settings.directory()), "FTP directory unavailable");
            FTPFile[] listed = client.mlistDir();
            require(FTPReply.isPositiveCompletion(client.getReplyCode()), "FTP server must support MLSD");
            FTPFile selected = selectLatest(listed, settings, Instant.now());
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            OutputStream limited = new FilterOutputStream(output) {
                private int count;
                @Override public void write(int value) throws IOException {
                    if (++count > EmployeeExcelReader.MAX_BYTES) throw new IOException("FTP file exceeds 20 MiB");
                    out.write(value);
                }
                @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                    if (length > EmployeeExcelReader.MAX_BYTES - count) throw new IOException("FTP file exceeds 20 MiB");
                    count += length;
                    out.write(bytes, offset, length);
                }
            };
            require(client.retrieveFile(selected.getName(), limited), "FTP download failed");
            FTPFile after = client.mlistFile(selected.getName());
            require(after != null && after.isFile() && after.getTimestamp() != null
                    && after.getSize() == selected.getSize()
                    && after.getTimestamp().toInstant().equals(selected.getTimestamp().toInstant())
                    && output.size() == selected.getSize(), "FTP file changed during download");
            return new Download(selected.getName(), selected.getTimestamp().toInstant(), output.toByteArray());
        } finally {
            if (client.isConnected()) {
                try { client.disconnect(); } catch (IOException ignored) { /* preserve primary result */ }
            }
        }
    }

    static FTPFile selectLatest(FTPFile[] files, Settings settings, Instant now) throws IOException {
        Pattern pattern = Pattern.compile(settings.filenameRegex());
        List<FTPFile> candidates = new ArrayList<>();
        for (FTPFile file : files) {
            String name = file.getName();
            if (!file.isFile() || name == null || !pattern.matcher(name).matches()) continue;
            require(!name.contains("/") && !name.contains("\\") && !name.contains("\r") && !name.contains("\n")
                    && name.toLowerCase(Locale.ROOT).endsWith(".xlsx"), "Invalid matching FTP filename");
            require(file.getTimestamp() != null, "FTP file timestamp missing");
            candidates.add(file);
        }
        require(!candidates.isEmpty(), "No matching Excel file on FTP server");
        candidates.sort(Comparator.comparing((FTPFile file) -> file.getTimestamp().toInstant()).reversed());
        FTPFile latest = candidates.getFirst();
        require(candidates.size() == 1 || !latest.getTimestamp().equals(candidates.get(1).getTimestamp()),
                "Multiple latest Excel files have the same timestamp");
        Duration age = Duration.between(latest.getTimestamp().toInstant(), now);
        // Do not silently fall back to yesterday's file when today's upload is in progress.
        require(age.compareTo(settings.minimumAge()) >= 0 && age.compareTo(settings.maximumAge()) <= 0,
                "Latest FTP file is too new, stale or future-dated");
        require(latest.getSize() > 0 && latest.getSize() <= EmployeeExcelReader.MAX_BYTES, "Invalid FTP file size");
        return latest;
    }
    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}
