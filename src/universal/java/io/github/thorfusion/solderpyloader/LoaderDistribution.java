package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

final class LoaderDistribution {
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
