package io.github.thorfusion.solderpyloader;

import org.apache.commons.io.IOUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class InstallTransaction implements AutoCloseable {
    private static final String FOLDER = "transactions";
    private static final String JOURNAL = "transaction.json";
    private static final String READY = "backups.ready";
    private static final String DONE = "commit.complete";
    private static final String STATE = "state-before.json";
    private static final String BACKUP = "backup/files/";

    private final RuntimePaths paths;
    private final Path work;
    final Path content;

    private static class Journal {
        int version = 1;
        boolean stateExisted;
        List<Entry> entries = new ArrayList<>();
    }

    private static class Entry {
        String path, action;
        boolean existed;
        Long size;
    }

    InstallTransaction(RuntimePaths paths) throws IOException {
        this.paths = paths;
        Path parent = PathSafety.resolve(paths.game, RuntimePaths.DATA + "/" + FOLDER);
        Files.createDirectories(parent);
        work = Files.createTempDirectory(parent, "transaction-");
        content = Files.createDirectory(work.resolve("content"));
    }

    static void recover(RuntimePaths paths) throws IOException {
        Path root = PathSafety.resolve(paths.game, RuntimePaths.DATA + "/" + FOLDER);
        if (Files.notExists(root)) return;
        try (DirectoryStream<Path> dirs = Files.newDirectoryStream(root, "transaction-*")) {
            for (Path dir : dirs) {
                Path safe = PathSafety.resolve(root, dir.getFileName().toString());
                require(Files.isDirectory(safe), "Invalid transaction directory");
                finish(paths, safe);
            }
        }
    }

    void commit(Collection<String> installs, Collection<String> removals, InstalledState next) throws IOException {
        Journal journal = new Journal();
        Path state = PathSafety.resolve(paths.dataDirectory(), InstalledState.FILE);
        journal.stateExisted = Files.isRegularFile(state);
        long bytes = journal.stateExisted ? Files.size(state) : 0;
        byte[] updated = next.encode();
        if (installs.isEmpty() && removals.isEmpty() && bytes == updated.length) {
            try (InputStream saved = Files.newInputStream(state)) {
                if (IOUtils.contentEquals(saved, new ByteArrayInputStream(updated))) return;
            }
        }
        Set<String> unique = new HashSet<>();
        for (String name : installs) journal.entries.add(entry(name, "install", unique));
        for (String name : removals) journal.entries.add(entry(name, "remove", unique));
        for (Entry entry : journal.entries) {
            if (entry.existed) bytes = DiskSpace.add(bytes, entry.size);
        }
        DiskSpace.check(work, DiskSpace.add(bytes, updated.length), "back up the installed files");
        sync(Files.write(work.resolve(InstalledState.FILE), updated));
        byte[] record = JsonSupport.GSON.toJson(journal).getBytes(StandardCharsets.UTF_8);
        require(record.length <= InstalledState.MAX_BYTES, "Too many paths to back up");
        sync(Files.write(work.resolve(JOURNAL), record));
        if (journal.stateExisted) copy(state, work.resolve(STATE));
        for (Entry entry : journal.entries) {
            if (entry.existed) copy(paths.output(entry.path), work.resolve(BACKUP + entry.path));
        }

        // From here until commit.complete, a restart must restore both files and state.
        sync(Files.createFile(work.resolve(READY)));
        for (Entry entry : journal.entries) {
            Path target = paths.output(entry.path);
            if ("remove".equals(entry.action)) {
                Files.deleteIfExists(target);
            } else {
                Path staged = PathSafety.resolve(content, entry.path);
                sync(staged);
                replace(staged, target);
            }
        }
        replace(work.resolve(InstalledState.FILE), state);
        sync(Files.createFile(work.resolve(DONE)));
    }

    private Entry entry(String name, String action, Set<String> unique) throws IOException {
        Entry entry = new Entry();
        entry.path = PathSafety.normalizeRelative(name, false);
        require(unique.add(PathSafety.key(entry.path)), "Conflicting writes to " + name);
        entry.action = action;
        Path target = paths.output(entry.path);
        entry.existed = Files.isRegularFile(target);
        if (entry.existed) entry.size = Files.size(target);
        return entry;
    }

    @Override
    public void close() throws IOException {
        finish(paths, work);
    }

    private static void finish(RuntimePaths paths, Path work) throws IOException {
        Path ready = PathSafety.resolve(work, READY);
        if (!Files.notExists(ready)) {
            require(Files.isRegularFile(ready), "Unreadable transaction marker in " + work);
            Path done = PathSafety.resolve(work, DONE);
            if (Files.notExists(done)) rollback(paths, work);
            else require(Files.isRegularFile(done), "Unreadable commit marker in " + work);
            // Delete this marker first so interrupted cleanup is safe to repeat.
            Files.delete(ready);
        }
        Files.walkFileTree(work, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void rollback(RuntimePaths paths, Path work) throws IOException {
        Journal journal = JsonSupport.decode(JsonSupport.read(PathSafety.resolve(work, JOURNAL),
            InstalledState.MAX_BYTES), Journal.class);
        require(journal.version == 1 && journal.entries != null, "Damaged update journal in " + work);
        Path state = PathSafety.resolve(paths.dataDirectory(), InstalledState.FILE);
        Path savedState = PathSafety.resolve(work, STATE);
        require(!journal.stateExisted || Files.isRegularFile(savedState), "Missing previous install state");

        // Validate the entire journal before restoring anything. Version 1 also covers 0.3.x.
        Set<String> names = new HashSet<>();
        for (Entry entry : journal.entries) {
            require(entry != null && ("install".equals(entry.action) || "remove".equals(entry.action)),
                "Invalid transaction entry");
            entry.path = PathSafety.normalizeRelative(entry.path, false);
            require(names.add(PathSafety.key(entry.path)), "Duplicate backup entry");
            paths.output(entry.path);
            if (entry.existed) {
                Path backup = PathSafety.resolve(work, BACKUP + entry.path);
                require(Files.isRegularFile(backup) && (entry.size == null || entry.size == Files.size(backup)),
                    "Missing or incomplete backup for " + entry.path);
            }
        }

        for (Entry entry : journal.entries) {
            Path file = paths.output(entry.path);
            if (entry.existed) copy(work.resolve(BACKUP + entry.path), file);
            else Files.deleteIfExists(file);
        }
        if (journal.stateExisted) copy(savedState, state);
        else Files.deleteIfExists(state);
    }

    private static void copy(Path source, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        sync(Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING));
    }

    private static void replace(Path source, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void sync(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }
}
