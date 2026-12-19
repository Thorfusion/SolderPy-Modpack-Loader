package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

final class LoaderDistribution {
    static ManifestSource manifestSource(RuntimePaths paths, LoaderConfig config) {
        validate(config);
        if (!config.isFileBased()) return new BootstrapClient(config, paths.game);
        return new LocalManifestClient(paths.game, config);
    }

    static void validate(LoaderConfig config) {
        if (config.manifestVerification != null) ManifestVerifier.validateConfiguration(config.manifestVerification);
        if (config.clientId != null) {
            LoaderException.require(config.clientId.length() <= 255, "Invalid clientId");
        }
    }

    static void verifyLocal(JsonObject json, LoaderConfig config) {
        if (config.manifestVerification != null) ManifestVerifier.verify(json, config.manifestVerification);
    }
}
