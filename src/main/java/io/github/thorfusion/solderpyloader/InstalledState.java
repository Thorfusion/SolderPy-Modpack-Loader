package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class InstalledState {
    static final String FILE = "state.json";
    static final int MAX_BYTES = 128 * 1024 * 1024;

    int version = 1;
    String api, manifestFile, modpack, target, source, platform;
    List<Long> launcherOwnedMemberships;
    String build, manifestHash, etag;
    boolean technicZipFallback;
    BootstrapManifest manifest;
    JsonObject signedManifest;
    List<Long> selectedMemberships;
    List<RememberedSelection> selectedOptions;
    Map<String, FileMetadata> launcherFileMetadata = new LinkedHashMap<>();
    Map<String, Receipt> receipts = new LinkedHashMap<>();

    static InstalledState load(Path directory) throws IOException {
        Path file = PathSafety.resolve(directory, FILE);
        if (Files.notExists(file)) return new InstalledState();
        JsonObject json = JsonSupport.read(file, MAX_BYTES);
        // Gson treats a JSON null as a JsonNull rather than a nullable JsonObject.
        if (json.has("signedManifest") && json.get("signedManifest").isJsonNull()) json.remove("signedManifest");
        InstalledState state = JsonSupport.decode(json, InstalledState.class);
        require(state.version == 1 && state.receipts != null, "Unrecognized installation state");
        if (state.launcherFileMetadata == null) state.launcherFileMetadata = new LinkedHashMap<>();
        for (Receipt receipt : state.receipts.values()) {
            require(receipt != null && receipt.files != null, "Invalid package receipt");
            if (receipt.hashes == null) receipt.hashes = new LinkedHashMap<>();
            if (receipt.fileMetadata == null) receipt.fileMetadata = new LinkedHashMap<>();
        }
        return state;
    }

    boolean matchesSelectionContext(LoaderConfig config) {
        return manifest != null && Objects.equals(modpack, config.modpack) && Objects.equals(target, config.target)
            && Objects.equals(api, config.api) && Objects.equals(manifestFile, config.manifestFile)
            && Objects.equals(source, config.source) && Objects.equals(manifest.source, source)
            && Objects.equals(platform, config.platform);
    }

    boolean matches(LoaderConfig config) {
        return matchesSelectionContext(config)
            && Objects.equals(launcherOwnedMemberships, config.launcherOwnedMemberships);
    }

    void save(Path directory) throws IOException {
        byte[] json = JsonSupport.GSON.toJson(this).getBytes(StandardCharsets.UTF_8);
        require(json.length <= MAX_BYTES, "Installation state exceeds the size limit");
        Files.createDirectories(directory);
        Files.write(PathSafety.resolve(directory, FILE), json);
    }

    static class RememberedSelection {
        String groupKey, packageName;

        RememberedSelection(String groupKey, String packageName) {
            this.groupKey = groupKey;
            this.packageName = packageName;
        }
    }

    static class FileMetadata {
        String path;
        long size, lastModifiedNanos;

        static FileMetadata read(Path file, String relative) throws IOException {
            BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
            FileMetadata info = new FileMetadata();
            info.path = relative;
            info.size = attrs.size();
            info.lastModifiedNanos = attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS);
            return info;
        }

        boolean unchanged(FileMetadata previous) {
            return previous != null && path.equals(previous.path) && size == previous.size
                && lastModifiedNanos == previous.lastModifiedNanos;
        }
    }

    static class Receipt {
        String slug, version, md5, installKey;
        List<String> files = new ArrayList<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        Map<String, FileMetadata> fileMetadata = new LinkedHashMap<>();

        Receipt() {}

        Receipt(String slug, String version, String md5, String installKey,
                List<String> files, Map<String, String> hashes) {
            this.slug = slug;
            this.version = version;
            this.md5 = md5;
            this.installKey = installKey;
            this.files = files;
            this.hashes = hashes;
        }

        boolean matches(BootstrapManifest.Package item) {
            return item.name.equals(slug) && item.version.equals(version)
                && item.download.md5.equalsIgnoreCase(md5) && item.download.installKey().equals(installKey);
        }
    }
}
