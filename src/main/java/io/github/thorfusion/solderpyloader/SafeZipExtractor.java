package io.github.thorfusion.solderpyloader;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class SafeZipExtractor {
    private final long maxBytes;
    private final int maxEntries;

    SafeZipExtractor(long maxBytes, int maxEntries) {
        this.maxBytes = maxBytes;
        this.maxEntries = maxEntries;
    }

    static class Prepared {
        final Path archive;
        final String prefix;
        final Map<String, Long> files = new LinkedHashMap<>();
        long expandedBytes;

        Prepared(Path archive, String root) {
            this.archive = archive;
            String relative = PathSafety.normalizeRelative(root, true);
            prefix = relative.isEmpty() ? "" : relative + "/";
        }
    }

    Prepared prepare(Path archive, String root) throws IOException {
        Prepared plan = new Prepared(archive, root);
        try (ZipFile zip = open(archive)) {
            inspect(zip, plan, null);
        }
        return plan;
    }

    Map<String, String> extract(Prepared plan, Path staging) throws IOException {
        Map<String, String> hashes = new LinkedHashMap<>();
        byte[] buffer = new byte[65536];
        try (ZipFile zip = open(plan.archive)) {
            Map<String, ZipArchiveEntry> entries = new LinkedHashMap<>();
            inspect(zip, plan, entries);
            require(entries.size() == plan.files.size(), "Missing ZIP entries");
            for (Map.Entry<String, ZipArchiveEntry> entry : entries.entrySet()) {
                String name = entry.getKey();
                Path output = PathSafety.resolve(staging, name);
                Files.createDirectories(output.getParent());
                hashes.put(name, write(zip, entry.getValue(), output, buffer));
            }
        }
        return hashes;
    }

    private ZipFile open(Path archive) throws IOException {
        return ZipFile.builder().setPath(archive).setMaxNumberOfDisks(1).get();
    }

    private void inspect(ZipFile zip, Prepared plan, Map<String, ZipArchiveEntry> entries) {
        Set<String> names = new HashSet<>();
        Enumeration<ZipArchiveEntry> all = zip.getEntries();
        while (all.hasMoreElements()) {
            ZipArchiveEntry entry = all.nextElement();
            require(names.size() < maxEntries, "Too many ZIP entries");
            int type = entry.getUnixMode() & 0170000;
            require(!entry.isUnixSymlink() && (type == 0 || type == 0100000 || type == 0040000)
                && zip.canReadEntryData(entry), "Unsupported ZIP entry or link");
            String name = entry.getName();
            if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
            name = plan.prefix + PathSafety.normalizeRelative(name, false);
            require(names.add(PathSafety.key(name)), "Duplicate ZIP entry " + name);
            if (entry.isDirectory()) continue;
            if (entries == null) {
                require(entry.getSize() >= 0 && entry.getSize() <= maxBytes - plan.expandedBytes,
                    "ZIP exceeds the expanded size limit");
                plan.expandedBytes += entry.getSize();
                plan.files.put(name, entry.getSize());
            } else {
                require(Long.valueOf(entry.getSize()).equals(plan.files.get(name)), "ZIP changed during staging");
                entries.put(name, entry);
            }
        }
    }

    private String write(ZipFile zip, ZipArchiveEntry entry, Path output, byte[] buffer) throws IOException {
        MessageDigest md5 = Hashes.digest("MD5");
        CRC32 crc = new CRC32();
        long remaining = entry.getSize();
        try (InputStream input = zip.getInputStream(entry);
             OutputStream out = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW)) {
            int n;
            while ((n = input.read(buffer)) != -1) {
                require(n <= remaining, "ZIP entry is larger than declared");
                remaining -= n;
                md5.update(buffer, 0, n);
                crc.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
        }
        require(remaining == 0 && crc.getValue() == entry.getCrc(), "Damaged ZIP entry " + entry.getName());
        return Hashes.hex(md5.digest());
    }
}
