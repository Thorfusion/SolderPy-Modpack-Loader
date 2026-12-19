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
        for (Package item : selected) {
            Download file = item.download;
            if (file.jar()) paths.output(file.path);
            file.validate(item.name);
            Receipt old = previous.receipts.get(item.name);
            if (installed(item, old)) {
                claim(claimed, item, old.files);
                next.receipts.put(item.name, old);
            } else if (file.jar() && matches(paths.output(file.path), file.md5)
                    && (file.filesize == null || file.filesize == Files.size(paths.game.resolve(file.path)))) {
                claim(claimed, item, Collections.singleton(file.path));
                Receipt adopted = receipt(item, Collections.singletonMap(file.path, file.md5));
                adopted.fileMetadata.put(file.path, FileMetadata.read(paths.output(file.path), file.path));
                next.receipts.put(item.name, adopted);
            } else {
                changed.add(item);
            }
        }

        Path cache = PathSafety.resolve(paths.game, RuntimePaths.DATA + "/cache/downloads");
        DownloadManager downloads = new DownloadManager(limits.maxDownloadBytes, cache);
        try (InstallTransaction transaction = new InstallTransaction(paths)) {
            Set<String> writes = new LinkedHashSet<>();
            if (!changed.isEmpty()) {
                Map<String, Path> artifacts = download(changed, downloads);
                stage(changed, artifacts, claimed, transaction.content, next, writes);
            }

            Set<String> remove = obsolete(previous, claimed);
            if (manifest.updatePolicy.removeUnlistedModFiles && previous.build != null
                    && next.build != null && !previous.build.equals(next.build)) {
                mods.findUnlisted(next, claimed, remove);
            }
            status.accept("Installing " + writes.size() + (writes.size() == 1 ? " file" : " files")
                + ", removing " + remove.size());
            transaction.commit(writes, remove, next);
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
        if (!item.enforcesOnLaunch()) return true;
        for (String name : receipt.files) {
            Path file = paths.output(name);
            if (!Files.isRegularFile(file)) return false;
            FileMetadata info = FileMetadata.read(file, name);
            if (!alwaysHash && info.unchanged(receipt.fileMetadata.get(name))) continue;
            if (!matches(file, receipt.hashes.get(name))) return false;
            receipt.fileMetadata.put(name, info);
        }
        return true;
    }

    private Map<String, Path> download(List<Package> changed, DownloadManager downloads) throws IOException {
        DiskSpace.check(paths.dataDirectory(), downloads.additionalBytesRequired(changed), "download packages");
        Map<String, Package> unique = new LinkedHashMap<>();
        for (Package item : changed) unique.putIfAbsent(item.download.md5, item);
        Map<String, Path> files = new ConcurrentHashMap<>();
        status.downloads(unique.size(), files::size, downloads.received::sum);
        try {
            parallel(unique.values(), limits.maxConcurrentDownloads, item -> {
                status.accept("Downloading " + item.label());
                files.put(item.download.md5, downloads.download(item));
            });
        } finally {
            status.downloadsFinished();
        }
        return files;
    }

    private void stage(List<Package> changed, Map<String, Path> artifacts, Set<String> claimed,
                       Path content, InstalledState next, Set<String> writes) throws IOException {
        long bytes = 0;
        Map<Package, SafeZipExtractor.Prepared> archives = new LinkedHashMap<>();
        for (Package item : changed) {
            Download file = item.download;
            Path artifact = artifacts.get(file.md5);
            long size = Files.size(artifact);
            require(file.filesize == null || file.filesize == size, "Wrong file size for " + item.label());
            Collection<String> names;
            if (file.jar()) {
                names = Collections.singleton(file.path);
            } else {
                status.accept("Checking " + item.label());
                SafeZipExtractor.Prepared plan = zip.prepare(artifact, file.extractTo);
                archives.put(item, plan);
                size = plan.expandedBytes;
                names = plan.files.keySet();
            }
            claim(claimed, item, names);
            bytes = DiskSpace.add(bytes, size);
            for (String name : names) {
                Path output = paths.output(name);
                if (Files.exists(output)) bytes = DiskSpace.add(bytes, Files.size(output));
            }
        }
        DiskSpace.check(content, bytes, "stage packages and back up existing files");

        Map<Package, Receipt> staged = new ConcurrentHashMap<>();
        parallel(changed, limits.maxConcurrentExtractions, item -> {
            Download file = item.download;
            Map<String, String> hashes;
            if (file.jar()) {
                Path output = PathSafety.resolve(content, file.path);
                Files.createDirectories(output.getParent());
                Files.copy(artifacts.get(file.md5), output);
                hashes = Collections.singletonMap(file.path, file.md5);
            } else {
                status.accept("Extracting " + item.label());
                hashes = zip.extract(archives.get(item), content);
            }
            staged.put(item, receipt(item, hashes));
        });

        for (Package item : changed) {
            Receipt receipt = staged.get(item);
            for (String name : receipt.files) {
                Path file = paths.output(name);
                if (!matches(file, receipt.hashes.get(name))) {
                    writes.add(name);
                    file = content.resolve(name);
                }
                receipt.fileMetadata.put(name, FileMetadata.read(file, name));
            }
            next.receipts.put(item.name, receipt);
        }
    }

    private void claim(Set<String> claimed, Package item, Collection<String> names) throws IOException {
        for (String name : names) {
            paths.output(name);
            require(!mods.launcherOwns(item.name, name),
                item.label() + " conflicts with a launcher-owned mod at " + name);
            require(claimed.add(PathSafety.key(name)), "Multiple packages want to install " + name);
        }
    }

    private Set<String> obsolete(InstalledState previous, Set<String> claimed) throws IOException {
        Set<String> remove = new LinkedHashSet<>();
        for (Receipt old : previous.receipts.values()) {
            for (String name : old.files) {
                if (claimed.contains(PathSafety.key(name)) || mods.launcherOwns(old.slug, name)) continue;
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
        void run(Package item) throws IOException;
    }

    private static void parallel(Collection<Package> items, int limit, Task task) throws IOException {
        if (limit == 1 || items.size() < 2) {
            for (Package item : items) task.run(item);
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(items.size(), limit));
        try {
            List<Callable<Void>> jobs = new ArrayList<>();
            for (Package item : items) jobs.add(() -> {
                task.run(item);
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
            pool.shutdownNow();
        }
    }
}
