package io.github.thorfusion.solderpyloader;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.Normalizer;
import java.util.Locale;

final class RuntimePaths {
    static final String DATA = ".solderpy-loader";
    static final boolean MAC = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    final Path game;
    final Path jar;
    private Boolean caseSensitive;

    RuntimePaths(Path game, Path jar) {
        this.game = game.toAbsolutePath().normalize();
        this.jar = jar == null ? null : jar.toAbsolutePath().normalize();
    }

    static RuntimePaths locate(Class<?> anchor) {
        try {
            Path jar = Paths.get(anchor.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath();
            Path parent = jar.getParent();
            Path game = parent != null && "mods".equalsIgnoreCase(String.valueOf(parent.getFileName()))
                ? parent.getParent() : Paths.get("");
            return new RuntimePaths(game, jar);
        } catch (URISyntaxException e) {
            throw new LoaderException("Cannot find the loader JAR", e);
        }
    }

    Path configFile() {
        return game.resolve(LoaderConfig.FILE);
    }

    Path dataDirectory() {
        return game.resolve(DATA);
    }

    // The state directory already exists when we reconcile files or recover a transaction.
    String fileKey(String name) {
        if (caseSensitive == null) caseSensitive = Files.notExists(game.resolve(".SOLDERPY-LOADER"));
        if (MAC) name = Normalizer.normalize(name, Normalizer.Form.NFC);
        return caseSensitive ? name : PathSafety.key(name);
    }

    Path output(String relative) throws IOException {
        String normalized = PathSafety.normalizeRelative(relative, false);
        String name = PathSafety.key(normalized);
        Path file = PathSafety.resolve(game, normalized);
        LoaderException.require(!name.equals(DATA) && !name.startsWith(DATA + "/")
                && !name.equals(LoaderConfig.FILE) && !name.equals("config/solderpy-loader")
                && !name.startsWith("config/solderpy-loader/")
                && (jar == null || !file.toString().equalsIgnoreCase(jar.toString()))
                && !name.startsWith(".git/"), "Package uses a reserved loader path " + normalized);
        LoaderException.require(Files.notExists(file) || Files.isRegularFile(file),
            "Expected a file at " + normalized);
        return file;
    }
}
