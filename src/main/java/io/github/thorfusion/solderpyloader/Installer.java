package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Download;
import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;
import io.github.thorfusion.solderpyloader.InstalledState.FileMetadata;
import io.github.thorfusion.solderpyloader.InstalledState.Receipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class Installer {
    private final RuntimePaths paths;
    private final BootstrapManifest manifest;
    private final LoaderConfig.Limits limits;
    private final boolean alwaysHash;
    private final BootstrapWindow status;
    private final ModFiles mods;
    private final SafeZipExtractor zip;

    Installer(RuntimePaths paths, LoaderConfig config, BootstrapManifest manifest, BootstrapWindow status) {
        this.paths = paths;
        this.manifest = manifest;
        this.status = status;
        limits = config.limits;
        alwaysHash = config.alwaysHashFiles || manifest.updatePolicy.alwaysHashFiles;
        mods = new ModFiles(paths, alwaysHash);
        zip = new SafeZipExtractor(limits.maxExpandedBytes, limits.maxArchiveEntries);
    }

    boolean intact(List<Package> selected, InstalledState state) throws IOException {
        mods.verify(manifest.packages, state, new InstalledState());
        for (Package item : selected) {
            if (!installed(item, state.receipts.get(item.name))) return false;
        }
        return true;
    }

    void reconcile(List<Package> selected, InstalledState previous, InstalledState next) throws IOException {
        status.accept("Checking installed files");
        mods.verify(manifest.packages, previous, next);
        List<Package> changed = new ArrayList<>();
        Set<String> claimed = new HashSet<>();
        int checked = 0;
        for (Package item : selected) {
            status.count("Checking " + item.label(), checked++, selected.size(), "packages checked");
            Download file = item.download;
            Receipt current = previous.receipts.get(item.name);
            if (!installed(item, current)) {
                Path jar = file.jar() ? paths.output(file.path) : null;
                if (jar == null || !matches(jar, file.md5)
                        || (file.filesize != null && file.filesize != Files.size(jar))) {
                    changed.add(item);
                    continue;
                }
                current = receipt(item, Collections.singletonMap(file.path, file.md5));
                current.fileMetadata.put(file.path, FileMetadata.read(jar, file.path));
            }
            for (String name : current.files) claim(claimed, item, name);
            next.receipts.put(item.name, current);
        }

        Path cache = PathSafety.resolve(paths.game, RuntimePaths.DATA + "/cache/downloads");
        DownloadManager downloads = new DownloadManager(limits.maxDownloadBytes, cache);
        try (InstallTransaction transaction = new InstallTransaction(paths)) {
            Set<String> writes = new LinkedHashSet<>();
            if (!changed.isEmpty()) {
                Map<String, Path> artifacts = download(changed, downloads);
                stage(changed, artifacts, claimed, transaction.content, next, writes);
            }

            Set<String> remove = obsolete(previous, next);
            if (manifest.updatePolicy.removeUnlistedModFiles && previous.build != null
                    && next.build != null && !previous.build.equals(next.build)) {
                mods.findUnlisted(next, claimed, remove);
            }
            String message = "Installing " + writes.size() + (writes.size() == 1 ? " file" : " files")
                + ", removing " + remove.size();
            status.accept(message);
            int changes = writes.size() + remove.size();
            transaction.commit(writes, remove, next,
                done -> status.count("Applying modpack changes", done, changes, "files updated"));
        }
        try {
            downloads.prune(selected);
        } catch (IOException e) {
            status.accept("Could not clear unused downloads");
        }
    }

    private boolean installed(Package item, Receipt receipt) throws IOException {
        if (receipt == null || !receipt.matches(item)) return false;
        if (item.download.jar() && (!Collections.singletonList(item.download.path).equals(receipt.files)
            || !item.download.md5.equalsIgnoreCase(receipt.hashes.get(item.download.path)))) return false;
        boolean enforce = item.enforcesOnLaunch();
        String title = "Checking " + item.label();
        int checked = 0;
        for (String name : receipt.files) {
            Path file = paths.output(name);
            if (enforce) {
                if (!Files.isRegularFile(file)) return false;
                FileMetadata info = FileMetadata.read(file, name);
                if (alwaysHash || !info.unchanged(receipt.fileMetadata.get(name))) {
                    if (!matches(file, receipt.hashes.get(name))) return false;
                    receipt.fileMetadata.put(name, info);
                }
            }
            if (receipt.files.size() > 1) status.count(title, ++checked, receipt.files.size(),
                enforce ? "files checked" : "paths checked");
        }
        return true;
    }

    private Map<String, Path> download(List<Package> changed, DownloadManager downloads) throws IOException {
        Map<String, Package> unique = new LinkedHashMap<>();
        for (Package item : changed) unique.putIfAbsent(item.download.md5, item);
        DiskSpace.check(paths.dataDirectory(), downloads.additionalBytesRequired(unique.values()), "download packages");
        Map<String, Path> files = new ConcurrentHashMap<>();
        parallel(unique.values(), limits.maxConcurrentDownloads, files::size, downloads.received::sum,
            (item, progress) -> files.put(item.download.md5, downloads.download(item, progress)));
        return files;
    }

    private void stage(List<Package> changed, Map<String, Path> artifacts, Set<String> claimed,
                       Path content, InstalledState next, Set<String> writes) throws IOException {
        long bytes = 0;
        int files = 0;
        Map<Package, SafeZipExtractor.Prepared> archives = new LinkedHashMap<>();
        for (Package item : changed) {
            Download file = item.download;
            Path artifact = artifacts.get(file.md5);
            long size = Files.size(artifact);
            require(file.filesize == null || file.filesize == size, "Wrong file size for " + item.label());
            String title = "Checking " + item.label();
            Collection<String> names;
            if (file.jar()) {
                names = Collections.singleton(file.path);
            } else {
                status.accept(title);
                SafeZipExtractor.Prepared plan = zip.prepare(artifact, file.extractTo);
                archives.put(item, plan);
                size = plan.expandedBytes;
                names = plan.files.keySet();
            }
            bytes = DiskSpace.add(bytes, size);
            files += names.size();
            int inspected = 0;
            for (String name : names) {
                Path output = paths.output(name);
                claim(claimed, item, name);
                if (Files.exists(output)) bytes = DiskSpace.add(bytes, Files.size(output));
                if (names.size() > 1) status.count(title, ++inspected, names.size(), "archive paths checked");
            }
        }
        DiskSpace.check(content, bytes, "stage packages and back up existing files");

        Map<Package, Receipt> staged = new ConcurrentHashMap<>();
        parallel(changed, limits.maxConcurrentExtractions, staged::size, null, (item, progress) -> {
            Download file = item.download;
            Map<String, String> hashes;
            if (file.jar()) {
                progress.copy();
                Path output = PathSafety.resolve(content, file.path);
                Files.createDirectories(output.getParent());
                Files.copy(artifacts.get(file.md5), output);
                hashes = Collections.singletonMap(file.path, file.md5);
            } else {
                SafeZipExtractor.Prepared archive = archives.get(item);
                PackageProgress.Step step = progress.extract(archive.files.size());
                hashes = zip.extract(archive, content, count -> step.done = count);
            }
            staged.put(item, receipt(item, hashes));
        });

        status.accept("Checking prepared files");
        int checked = 0;
        for (Package item : changed) {
            Receipt receipt = staged.get(item);
            for (String name : receipt.files) {
                Path file = paths.output(name);
                if (!matches(file, receipt.hashes.get(name))) {
                    writes.add(name);
                    file = content.resolve(name);
                }
                receipt.fileMetadata.put(name, FileMetadata.read(file, name));
                status.count("Checking prepared files", ++checked, files, "files checked");
            }
            next.receipts.put(item.name, receipt);
        }
    }

    private void claim(Set<String> claimed, Package item, String name) {
        require(!mods.launcherOwns(item.name, name),
            item.label() + " conflicts with a launcher-owned mod at " + name);
        require(claimed.add(PathSafety.key(name)), "Multiple packages want to install " + name);
    }

    private Set<String> obsolete(InstalledState previous, InstalledState next) throws IOException {
        Set<String> remove = new LinkedHashSet<>();
        if (previous.receipts.isEmpty() || previous.receipts.equals(next.receipts)) return remove;
        Set<String> installed = new HashSet<>();
        for (Receipt current : next.receipts.values()) {
            for (String name : current.files) installed.add(paths.fileKey(name));
        }
        for (Receipt old : previous.receipts.values()) {
            for (String name : old.files) {
                if (installed.contains(paths.fileKey(name)) || mods.launcherOwns(old.slug, name)) continue;
                if (matches(paths.output(name), old.hashes.get(name))) remove.add(name);
            }
        }
        return remove;
    }

    private static boolean matches(Path path, String hash) throws IOException {
        return hash != null && Files.isRegularFile(path) && hash.equalsIgnoreCase(Hashes.md5(path));
    }

    private static Receipt receipt(Package item, Map<String, String> hashes) {
        return new Receipt(item.name, item.version, item.download.md5, item.download.installKey(),
            new ArrayList<>(hashes.keySet()), hashes);
    }

    private interface Task {
        void run(Package item, PackageProgress progress) throws IOException;
    }

    private void parallel(Collection<Package> items, int limit, IntSupplier completed,
                          LongSupplier received, Task task) throws IOException {
        int workers = Math.min(items.size(), limit);
        status.begin(items.size(), workers, completed, received);
        ExecutorService pool = workers > 1 ? Executors.newFixedThreadPool(workers) : null;
        try {
            if (pool == null) {
                for (Package item : items) run(item, task);
                return;
            }
            List<Callable<Void>> jobs = new ArrayList<>();
            for (Package item : items) jobs.add(() -> {
                run(item, task);
                return null;
            });
            for (Future<Void> job : pool.invokeAll(jobs)) job.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Installation interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof LoaderException) throw (LoaderException) cause;
            if (cause instanceof IOException) throw (IOException) cause;
            throw new LoaderException("Package installation failed", cause);
        } finally {
            if (pool != null) pool.shutdownNow();
            status.finish();
        }
    }

    private void run(Package item, Task task) throws IOException {
        PackageProgress progress = status.start(item);
        task.run(item, progress);
        progress.complete = true;
    }
}
