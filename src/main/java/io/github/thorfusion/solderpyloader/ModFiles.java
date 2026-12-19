package io.github.thorfusion.solderpyloader;

import io.github.thorfusion.solderpyloader.BootstrapManifest.Package;
import io.github.thorfusion.solderpyloader.InstalledState.FileMetadata;
import io.github.thorfusion.solderpyloader.InstalledState.Receipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class ModFiles {
    private final RuntimePaths paths;
    private final boolean alwaysHash;
    private final Set<String> nativeNames = new HashSet<>();
    private final Set<String> nativePaths = new HashSet<>();
    private boolean nativeArchive;

    ModFiles(RuntimePaths paths, boolean alwaysHash) {
        this.paths = paths;
        this.alwaysHash = alwaysHash;
    }

    void verify(List<Package> packages, InstalledState previous, InstalledState next) throws IOException {
        Map<String, Package> missing = new LinkedHashMap<>();
        for (Package item : packages) {
            if (!item.launcherOwned()) continue;
            nativeNames.add(item.name);
            if (!item.download.jar()) {
                require(!"MOD".equals(item.packageType()), "Launcher mod " + item.name + " needs a raw JAR MD5");
                nativeArchive = true;
                continue;
            }
            String md5 = item.download.md5;
            FileMetadata cached = previous.launcherFileMetadata.get(md5);
            if (!alwaysHash && cached != null && cached.path != null && cached.path.startsWith("mods/")) {
                Path file = PathSafety.resolve(paths.game, cached.path);
                if (Files.isRegularFile(file) && FileMetadata.read(file, cached.path).unchanged(cached)) {
                    next.launcherFileMetadata.put(md5, cached);
                    nativePaths.add(PathSafety.key(cached.path));
                    continue;
                }
            }
            missing.put(md5, item);
        }
        if (missing.isEmpty()) return;

        // Launchers rename files. Match the bytes instead of guessing a provider filename.
        for (Path file : mods()) {
            String hash = Hashes.md5(file);
            if (missing.remove(hash) == null) continue;
            String name = relative(file);
            next.launcherFileMetadata.put(hash, FileMetadata.read(file, name));
            nativePaths.add(PathSafety.key(name));
            if (missing.isEmpty()) return;
        }
        throw new LoaderException("Missing or wrong version: " + missing.values().iterator().next().label()
            + ". Repair the modpack in the launcher.");
    }

    boolean launcherOwns(String slug, String name) {
        return nativeNames.contains(slug) || nativePaths.contains(PathSafety.key(name));
    }

    void findUnlisted(InstalledState next, Set<String> claimed, Set<String> removals) throws IOException {
        Set<String> allowed = new HashSet<>(next.launcherFileMetadata.keySet());
        for (Receipt receipt : next.receipts.values()) allowed.addAll(receipt.hashes.values());
        for (Path file : mods()) {
            String name = relative(file);
            if (claimed.contains(PathSafety.key(name)) || file.equals(paths.jar)
                || isRuntime(file) || allowed.contains(Hashes.md5(file))) continue;
            require(!nativeArchive, "Cannot clean mods because a launcher-owned ZIP has no installed-file hashes");
            removals.add(name);
        }
    }

    private List<Path> mods() throws IOException {
        List<Path> files = new ArrayList<>();
        Path mods = PathSafety.resolve(paths.game, "mods");
        if (Files.isDirectory(mods)) {
            try (Stream<Path> entries = Files.walk(mods)) {
                entries.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).forEach(files::add);
            }
        }
        return files;
    }

    private String relative(Path file) {
        return paths.game.relativize(file).toString().replace('\\', '/');
    }

    private boolean isRuntime(Path file) {
        String name = PathSafety.key(file.getFileName().toString());
        if (!name.endsWith(".jar")) return false;
        if (name.contains("relauncher") || name.contains("solderpy-loader")) return true;
        try (JarFile jar = new JarFile(file.toFile(), false)) {
            return jar.getEntry("com/juanmuscaria/relauncher/Relauncher.class") != null
                || jar.getEntry("io/github/thorfusion/solderpyloader/SolderPyAgent.class") != null;
        } catch (IOException ignored) {
            return false;
        }
    }
}
