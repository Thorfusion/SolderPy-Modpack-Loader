package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

final class LoaderDistribution {
    static void validate(LoaderConfig config) {
        LoaderException.require(config.isFileBased() && config.manifestVerification == null
            && config.clientId == null, "The file-only loader requires an unsigned local manifest");
    }

    static void verifyLocal(JsonObject json, LoaderConfig config) {
        validate(config);
    }
}
