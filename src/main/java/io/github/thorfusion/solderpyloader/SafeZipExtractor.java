package io.github.thorfusion.solderpyloader;

import org.apache.tools.zip.ZipEntry;
import org.apache.tools.zip.ZipFile;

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
import java.util.function.IntConsumer;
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
        try (ZipFile zip = new ZipFile(archive.toFile(), "UTF-8")) {
            inspect(zip, plan, null);
        }
        return plan;
    }

    Map<String, String> extract(Prepared plan, Path staging, IntConsumer progress) throws IOException {
        Map<String, String> hashes = new LinkedHashMap<>();
        Set<Path> directories = new HashSet<>();
        byte[] buffer = new byte[65536];
        try (ZipFile zip = new ZipFile(plan.archive.toFile(), "UTF-8")) {
            Map<String, ZipEntry> entries = new LinkedHashMap<>();
            inspect(zip, plan, entries);
            require(entries.size() == plan.files.size(), "Missing ZIP entries");
            for (Map.Entry<String, ZipEntry> entry : entries.entrySet()) {
                String name = entry.getKey();
                Path output = staging.resolve(name);
                // Staging is private and links are rejected. Check each parent once, then use CREATE_NEW.
                Path parent = output.getParent();
                if (directories.add(parent)) {
                    PathSafety.resolve(staging, name);
                    Files.createDirectories(parent);
                }
                hashes.put(name, write(zip, entry.getValue(), output, buffer));
                progress.accept(hashes.size());
            }
        }
        return hashes;
    }

    private void inspect(ZipFile zip, Prepared plan, Map<String, ZipEntry> entries) {
        Set<String> names = new HashSet<>();
        Enumeration<ZipEntry> all = zip.getEntries();
        while (all.hasMoreElements()) {
            ZipEntry entry = all.nextElement();
            require(names.size() < maxEntries, "Too many ZIP entries");
            int type = entry.getUnixMode() & 0170000;
            require((type == 0 || type == (entry.isDirectory() ? 0040000 : 0100000))
                && zip.canReadEntryData(entry), "Unsupported ZIP entry or link");
            String name = entry.getName();
            if (entry.isDirectory()) name = name.substring(0, name.length() - 1);
            name = PathSafety.normalizeRelative(plan.prefix + name, false);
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

    private String write(ZipFile zip, ZipEntry entry, Path output, byte[] buffer) throws IOException {
        MessageDigest md5 = Hashes.digest("MD5");
        CRC32 crc = new CRC32();
        long remaining = entry.getSize();
        try (InputStream input = zip.getInputStream(entry);
             OutputStream out = Files.newOutputStream(output, StandardOpenOption.CREATE_NEW)) {
            // The inflater can return a few hundred bytes per read. Batch the disk writes.
            int n, used = 0;
            while ((n = input.read(buffer, used, buffer.length - used)) != -1) {
                require(n <= remaining, "ZIP entry is larger than declared");
                remaining -= n;
                used += n;
                if (used == buffer.length || remaining == 0) {
                    md5.update(buffer, 0, used);
                    crc.update(buffer, 0, used);
                    out.write(buffer, 0, used);
                    used = 0;
                }
            }
        }
        require(remaining == 0 && crc.getValue() == entry.getCrc(), "Damaged ZIP entry " + entry.getName());
        return Hashes.hex(md5.digest());
    }
}
