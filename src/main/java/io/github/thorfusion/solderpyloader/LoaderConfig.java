package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class LoaderConfig {
    static final String FILE = "config/solderpy-loader.json";

    boolean enabled = true;
    String modpack;
    String build = "recommended";
    String target = "auto";
    String source = "hybrid";
    String platform;
    List<Long> launcherOwnedMemberships;

    JsonObject manifest;
    String manifestFile;
    String api;
    transient URI apiUri;
    String clientId;
    ManifestVerification manifestVerification;

    String bootstrapJava;
    Integer bootstrapJavaMajor;
    boolean failOpen;
    boolean alwaysHashFiles;
    Limits limits = new Limits();

    static class ManifestVerification {
        boolean required;
        String algorithm, curve, publicKeyFormat, encoding, keyId, publicKey;
        transient java.security.PublicKey parsedPublicKey;
    }

    static class Limits {
        long maxDownloadBytes = 512L << 20;
        long maxExpandedBytes = 2L << 30;
        int maxArchiveEntries = 100000;
        int maxConcurrentDownloads = 4;
        int maxConcurrentExtractions = 1;

        void check() {
            range(maxDownloadBytes, 512L << 20, "maxDownloadBytes");
            range(maxExpandedBytes, 2L << 30, "maxExpandedBytes");
            range(maxArchiveEntries, 100000, "maxArchiveEntries");
            range(maxConcurrentDownloads, 16, "maxConcurrentDownloads");
            range(maxConcurrentExtractions, 16, "maxConcurrentExtractions");
        }

        private static void range(long n, long max, String field) {
            require(n > 0 && n <= max, field + " must be between 1 and " + max);
        }
    }

    static LoaderConfig load(Path file) throws IOException {
        JsonObject json = JsonSupport.read(file, JsonSupport.MANIFEST_LIMIT);
        if (json.has("manifest") && json.get("manifest").isJsonNull()) json.remove("manifest");
        require(!json.has("apiKey") && !json.has("api_key") && !json.has("k"),
            "Remove the API key from the loader configuration");
        require(!json.has("selections"), "Optional selections belong in the manifest");
        LoaderConfig config = JsonSupport.decode(json, LoaderConfig.class);
        if (config.enabled) config.validate();
        return config;
    }

    private void validate() {
        modpack = trim(modpack);
        build = trim(build);
        target = option(target);
        source = source == null ? "hybrid" : option(source);
        platform = option(platform);
        require(modpack != null && modpack.matches("[a-zA-Z0-9_-][a-zA-Z0-9._-]{0,254}"),
            "Invalid modpack slug");
        require(build != null && !build.equals(".") && !build.equals("..")
            && build.matches("[^/\\\\?#\\p{Cntrl}]+"), "Invalid build");
        require(Arrays.asList("auto", "server", "client").contains(target), "Invalid target");
        require("hybrid".equals(source) || "solder".equals(source), "Invalid source");
        require(platform == null || Arrays.asList("technic", "modrinth", "curseforge", "prism")
            .contains(platform), "Invalid platform");
        if (launcherOwnedMemberships != null) {
            for (Long id : launcherOwnedMemberships) require(id != null && id > 0, "Invalid membership ID");
            launcherOwnedMemberships = new ArrayList<>(new TreeSet<>(launcherOwnedMemberships));
        }

        api = trim(api);
        clientId = trim(clientId);
        manifestFile = trim(manifestFile);
        int count = (api == null ? 0 : 1) + (manifest == null ? 0 : 1) + (manifestFile == null ? 0 : 1);
        require(count == 1, "Set exactly one of api, manifest or manifestFile");
        if (api != null) {
            if (!api.endsWith("/")) api += "/";
            apiUri = PathSafety.url(api);
            require(apiUri.getQuery() == null && apiUri.getPath().endsWith("/api/")
                && apiUri.normalize().equals(apiUri), "The Solder URL must end with /api/");
        } else {
            require(clientId == null, "clientId requires the webserver API");
            if (manifestFile != null) {
                manifestFile = PathSafety.normalizeRelative(manifestFile, false);
                require(manifestFile.startsWith("config/solderpy-loader/"),
                    "Keep manifestFile under config/solderpy-loader/");
            }
        }
        bootstrapJava = trim(bootstrapJava);
        require(bootstrapJavaMajor == null || bootstrapJavaMajor >= 8, "The bootstrap worker needs Java 8 or newer");
        require(limits != null, "Missing limits");
        limits.check();
        LoaderDistribution.validate(this);
    }

    boolean isFileBased() {
        return api == null;
    }

    void resolveTarget(String side) {
        if (!"auto".equals(target)) return;
        require("server".equalsIgnoreCase(side) || "client".equalsIgnoreCase(side),
            "Cannot determine the side. Set target to server or client");
        target = side.toLowerCase(Locale.ROOT);
    }

    static String trim(String value) {
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    private static String option(String value) {
        String text = trim(value);
        return text == null ? null : text.toLowerCase(Locale.ROOT);
    }
}
