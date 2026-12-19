package io.github.thorfusion.solderpyloader;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;

final class RuntimePaths {
    static final String DATA = ".solderpy-loader";
    final Path game;
    final Path jar;

    RuntimePaths(Path game, Path jar) {
        this.game = game.toAbsolutePath().normalize();
        this.jar = jar.toAbsolutePath().normalize();
    }

    static RuntimePaths locate(Class<?> anchor) {
        try {
            Path jar = Paths.get(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
            return new RuntimePaths(Paths.get(""), jar);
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
}
