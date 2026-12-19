package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

final class LoaderDistribution {
    static ManifestSource manifestSource(RuntimePaths paths, LoaderConfig config) {
        validate(config);
        return new LocalManifestClient(paths.game, config);
    }

    static void validate(LoaderConfig config) {
        LoaderException.require(config.isFileBased() && config.manifestVerification == null
            && config.clientId == null, "The file-only loader requires an unsigned local manifest");
    }

    static void verifyLocal(JsonObject json, LoaderConfig config) {
        validate(config);
    }
}
