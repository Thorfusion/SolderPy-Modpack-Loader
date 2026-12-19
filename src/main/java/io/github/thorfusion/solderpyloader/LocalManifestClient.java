package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

final class LocalManifestClient {
    private final Path game;
    private final LoaderConfig config;

    LocalManifestClient(Path game, LoaderConfig config) {
        this.game = game;
        this.config = config;
    }

    BootstrapManifest read() throws IOException {
        JsonObject json = config.manifest;
        if (json == null) {
            String name = config.manifestFile.replace("{target}", config.target);
            json = JsonSupport.read(PathSafety.resolve(game, name), JsonSupport.MANIFEST_LIMIT);
        }
        LoaderDistribution.verifyLocal(json, config);
        BootstrapManifest manifest = JsonSupport.decode(json, BootstrapManifest.class);
        manifest.validate(config.modpack, config.target, config.source);
        manifest.applyConfiguredOwnership(config.launcherOwnedMemberships);
        // A pack author can edit a bundled snapshot without changing manifest_hash.
        manifest.manifestHash = Hashes.sha256(JsonSupport.GSON.toJson(json).getBytes(StandardCharsets.UTF_8));
        return manifest;
    }
}
