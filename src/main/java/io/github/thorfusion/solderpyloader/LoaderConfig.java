package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class LoaderConfig {
    static final long DEFAULT_MAX_DOWNLOAD_BYTES = 512L * 1024L * 1024L;
    static final long DEFAULT_MAX_EXPANDED_BYTES = 2L * 1024L * 1024L * 1024L;
    static final int DEFAULT_MAX_ARCHIVE_ENTRIES = 100_000;
    static final int DEFAULT_MAX_CONCURRENT_DOWNLOADS = 4;
    static final int MAX_CONCURRENT_DOWNLOADS = 16;
    static final int DEFAULT_MAX_CONCURRENT_EXTRACTIONS = 1;
    static final int MAX_CONCURRENT_EXTRACTIONS = 16;
    static final int DEFAULT_BOOTSTRAP_JAVA_MAJOR = 25;

    boolean enabled = true;
    String api;
    JsonObject manifest;
    String manifestFile;
    String modpack;
    String build = "recommended";
    String target = "auto";
    String source = "hybrid";
    String platform;
    List<Long> launcherOwnedMemberships;
    String clientId;
    String bootstrapJava;
    Integer bootstrapJavaMajor = DEFAULT_BOOTSTRAP_JAVA_MAJOR;
    boolean failOpen;
    boolean alwaysHashFiles;
    ManifestVerification manifestVerification;
    @SerializedName("selections") JsonElement legacySelections;
    Limits limits = new Limits();

    transient URI apiUri;

    static final class Limits {
        long maxDownloadBytes = DEFAULT_MAX_DOWNLOAD_BYTES;
        long maxExpandedBytes = DEFAULT_MAX_EXPANDED_BYTES;
        int maxArchiveEntries = DEFAULT_MAX_ARCHIVE_ENTRIES;
        int maxConcurrentDownloads = DEFAULT_MAX_CONCURRENT_DOWNLOADS;
        int maxConcurrentExtractions = DEFAULT_MAX_CONCURRENT_EXTRACTIONS;
    }

    static final class ManifestVerification {
        boolean required;
        String algorithm;
        String curve;
        String publicKeyFormat;
        String encoding;
        String keyId;
        String publicKey;
        transient PublicKey parsedPublicKey;
    }

    static LoaderConfig load(Path file) throws LoaderException {
        if (!Files.isRegularFile(file)) {
            throw new LoaderException("Missing bootstrap configuration: " + file);
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            LoaderConfig config = JsonSupport.GSON.fromJson(reader, LoaderConfig.class);
            if (config == null) {
                throw new LoaderException("Bootstrap configuration is empty: " + file);
            }
            config.validate();
            return config;
        } catch (JsonParseException e) {
            throw new LoaderException("Invalid JSON in bootstrap configuration: " + file, e);
        } catch (IOException e) {
            throw new LoaderException("Could not read bootstrap configuration: " + file, e);
        }
    }

    static boolean shouldRelaunch(Path file) {
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return load(file).enabled;
        } catch (LoaderException e) {
            // Relaunch so premain can report the complete, fatal configuration error.
            return true;
        }
    }

    private void validate() throws LoaderException {
        if (!enabled) {
            return;
        }
        requireText(modpack, "modpack");
        requireText(build, "build");
        requireText(target, "target");

        if (api != null) {
            requireText(api, "api");
            api = api.trim();
        }
        if (manifestFile != null) {
            requireText(manifestFile, "manifestFile");
            manifestFile = PathSafety.normalizeRelative(manifestFile.trim(), false);
            if (!PathSafety.collisionKey(manifestFile).startsWith("config/solderpy-loader/")) {
                throw new LoaderException("manifestFile must be inside config/solderpy-loader/");
            }
        }
        int sourceCount = (api == null ? 0 : 1) + (manifest == null ? 0 : 1) +
            (manifestFile == null ? 0 : 1);
        if (sourceCount != 1) {
            throw new LoaderException("Configure exactly one of api, manifest, or manifestFile");
        }
        LoaderDistribution.validateConfiguration(this);
        modpack = modpack.trim();
        build = build.trim();
        target = target.trim().toLowerCase(Locale.ROOT);
        source = source == null ? "hybrid" : source.trim().toLowerCase(Locale.ROOT);
        platform = platform == null ? null : platform.trim().toLowerCase(Locale.ROOT);
        // Keep legacy slugs and accept the dotted names allowed by solder.py exports.
        if (!modpack.matches("[A-Za-z0-9_-]+") &&
            !modpack.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,254}")) {
            throw new LoaderException("modpack must be a Solder slug using letters, digits, '_' or '-'. " +
                "Dotted slugs must start with a letter or digit and contain at most 255 characters.");
        }
        if (!"auto".equals(target) && !"client".equals(target) && !"server".equals(target)) {
            throw new LoaderException("target must be auto, client, or server");
        }
        if (!"hybrid".equals(source) && !"solder".equals(source)) {
            throw new LoaderException("source must be hybrid or solder");
        }
        if (platform != null && platform.isEmpty()) {
            platform = null;
        }
        if (platform != null && !"modrinth".equals(platform) &&
            !"curseforge".equals(platform) && !"prism".equals(platform) &&
            !"technic".equals(platform)) {
            throw new LoaderException("platform must be modrinth, curseforge, prism, or technic");
        }
        if (launcherOwnedMemberships != null) {
            if (launcherOwnedMemberships.size() > 100_000) {
                throw new LoaderException("launcherOwnedMemberships contains too many entries");
            }
            Set<Long> unique = new LinkedHashSet<Long>();
            for (Long membership : launcherOwnedMemberships) {
                if (membership == null || membership.longValue() <= 0) {
                    throw new LoaderException(
                        "launcherOwnedMemberships contains an invalid membership ID");
                }
                unique.add(membership);
            }
            launcherOwnedMemberships = new ArrayList<Long>(unique);
            Collections.sort(launcherOwnedMemberships);
        }
        if (clientId != null && clientId.trim().isEmpty()) {
            clientId = null;
        } else if (clientId != null) {
            clientId = clientId.trim();
        }
        if (isFileBased() && clientId != null) {
            throw new LoaderException("clientId is only supported with the webserver API");
        }
        if (bootstrapJava != null && bootstrapJava.trim().isEmpty()) {
            bootstrapJava = null;
        } else if (bootstrapJava != null) {
            bootstrapJava = bootstrapJava.trim();
        }
        if (bootstrapJavaMajor == null) {
            bootstrapJavaMajor = DEFAULT_BOOTSTRAP_JAVA_MAJOR;
        }
        if (bootstrapJavaMajor < 8) {
            throw new LoaderException("bootstrapJavaMajor must be Java 8 or newer");
        }
        if (legacySelections != null) {
            throw new LoaderException(
                "The selections configuration field is no longer supported; " +
                "optional definitions and defaults must be supplied by the bootstrap manifest");
        }
        if (limits == null) {
            limits = new Limits();
        }
        if (limits.maxDownloadBytes <= 0 || limits.maxDownloadBytes > DEFAULT_MAX_DOWNLOAD_BYTES) {
            throw new LoaderException("limits.maxDownloadBytes must be between 1 and " +
                DEFAULT_MAX_DOWNLOAD_BYTES);
        }
        if (limits.maxExpandedBytes <= 0 || limits.maxExpandedBytes > DEFAULT_MAX_EXPANDED_BYTES) {
            throw new LoaderException("limits.maxExpandedBytes must be between 1 and " +
                DEFAULT_MAX_EXPANDED_BYTES);
        }
        if (limits.maxArchiveEntries <= 0 ||
            limits.maxArchiveEntries > DEFAULT_MAX_ARCHIVE_ENTRIES) {
            throw new LoaderException("limits.maxArchiveEntries must be between 1 and " +
                DEFAULT_MAX_ARCHIVE_ENTRIES);
        }
        if (limits.maxConcurrentDownloads <= 0 ||
            limits.maxConcurrentDownloads > MAX_CONCURRENT_DOWNLOADS) {
            throw new LoaderException("limits.maxConcurrentDownloads must be between 1 and " +
                MAX_CONCURRENT_DOWNLOADS);
        }
        if (limits.maxConcurrentExtractions <= 0 ||
            limits.maxConcurrentExtractions > MAX_CONCURRENT_EXTRACTIONS) {
            throw new LoaderException("limits.maxConcurrentExtractions must be between 1 and " +
                MAX_CONCURRENT_EXTRACTIONS);
        }

    }

    boolean isFileBased() {
        return manifest != null || manifestFile != null;
    }

    void resolveTarget(String detectedTarget) throws LoaderException {
        if (!"auto".equals(target)) {
            return;
        }
        String detected = detectedTarget == null
            ? ""
            : detectedTarget.trim().toLowerCase(Locale.ROOT);
        if (!"client".equals(detected) && !"server".equals(detected)) {
            throw new LoaderException(
                "Relauncher could not determine whether this is a client or server launch; " +
                "set target explicitly in config/solderpy-loader.json");
        }
        target = detected;
    }

    private static void requireText(String value, String field) throws LoaderException {
        if (value == null || value.trim().isEmpty()) {
            throw new LoaderException("Missing required configuration field: " + field);
        }
    }
}
