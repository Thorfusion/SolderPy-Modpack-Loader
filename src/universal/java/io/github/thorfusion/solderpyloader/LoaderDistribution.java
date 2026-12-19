package io.github.thorfusion.solderpyloader;

final class LoaderDistribution {
    static void validate(LoaderConfig config) {
        if (config.clientId != null) {
            LoaderException.require(config.clientId.length() <= 255, "Invalid clientId");
        }
    }
}
