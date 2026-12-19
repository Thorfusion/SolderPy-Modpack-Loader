package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class BootstrapEngine {
    private final RuntimePaths paths;
    private final LoaderConfig config;
    private final BootstrapWindow status;

    BootstrapEngine(RuntimePaths paths, LoaderConfig config, BootstrapWindow status) {
        this.paths = paths;
        this.config = config;
        this.status = status;
    }

    void run() {
        if (!config.enabled) return;
        try {
            Path data = PathSafety.resolve(paths.game, RuntimePaths.DATA);
            Files.createDirectories(data);
            Path file = PathSafety.resolve(data, "update.lock");
            try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                require(lock != null, "Another modpack update is running");
                InstallTransaction.recover(paths);
                update();
            }
        } catch (OverlappingFileLockException e) {
            throw new LoaderException("Another modpack update is running");
        } catch (IOException e) {
            throw new LoaderException("Cannot update the modpack (" + e.getClass().getSimpleName() + ")", e);
        }
    }

    private void update() throws IOException {
        status.accept("Checking " + config.modpack + " for updates");
        InstalledState previous = InstalledState.load(paths.dataDirectory());
        boolean compatible = previous.matches(config);
        ManifestSource source = LoaderDistribution.manifestSource(paths, config);
        InstalledState next = new InstalledState();
        BootstrapManifest manifest;
        try {
            manifest = source.load(previous, next, compatible);
        } catch (IOException e) {
            if (config.failOpen && previousIntact()) return;
            throw e;
        }
        status.accept("Found " + config.modpack + " " + manifest.build.version);
        Collection<Long> choices = select(manifest, previous);
        List<Package> selected = SelectionResolver.resolve(manifest, choices);
        next.manifest = manifest;
        next.modpack = config.modpack;
        next.api = config.api;
        next.target = config.target;
        next.source = config.source;
        next.manifestFile = config.manifestFile;
        next.platform = config.platform;
        next.launcherOwnedMemberships = config.launcherOwnedMemberships;
        next.build = manifest.build.version;
        next.manifestHash = manifest.manifestHash;
        next.selectedMemberships = new ArrayList<>(choices);
        next.selectedOptions = SelectionResolver.remember(manifest, choices);

        // Keep receipts across native ownership changes, but never remove another pack's files.
        if (!previous.matchesSelectionContext(config)) previous = new InstalledState();
        try {
            new Installer(paths, config, manifest, status).reconcile(selected, previous, next);
        } catch (DownloadManager.DownloadFailure e) {
            if (config.failOpen && e.getSuppressed().length == 0 && previousIntact()) return;
            throw e;
        }
        status.accept(config.modpack + " " + next.build + " is ready");
    }

    private Collection<Long> select(BootstrapManifest manifest, InstalledState previous) {
        Collection<Long> defaults = manifest.selectionPolicy.defaultMemberships;
        if ("server".equals(config.target)) return defaults;
        if (previous.matches(config) && canReuse(manifest, previous)) return previous.selectedMemberships;
        Collection<Long> initial = defaults;
        if (previous.matchesSelectionContext(config)) {
            try {
                Collection<Long> restored = SelectionResolver.restore(manifest, previous);
                SelectionResolver.resolve(manifest, restored);
                initial = restored;
            } catch (LoaderException invalidChoices) {
                status.accept("The previous selection no longer fits this build. Using pack defaults.");
            }
        }
        return status.choose(manifest, initial);
    }

    static boolean sameManifest(InstalledState state, BootstrapManifest manifest) {
        return manifest.manifestHash.equals(state.manifestHash) && manifest.build.version.equals(state.build);
    }

    static boolean canReuse(BootstrapManifest manifest, InstalledState previous) {
        if (!sameManifest(previous, manifest) || previous.selectedMemberships == null) return false;
        try {
            SelectionResolver.resolve(manifest, previous.selectedMemberships);
            return true;
        } catch (LoaderException invalidChoices) {
            return false;
        }
    }

    boolean previousIntact() {
        try {
            InstalledState state = InstalledState.load(paths.dataDirectory());
            if (!state.matches(config)) return false;
            BootstrapManifest previous = LoaderDistribution.manifestSource(paths, config).previousManifest(state);
            if (!canReuse(previous, state)) return false;
            List<Package> selected = SelectionResolver.resolve(previous, state.selectedMemberships);
            if (!new Installer(paths, config, previous, status).intact(selected, state)) return false;
            status.accept("Update unavailable. Using verified build " + state.build);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
