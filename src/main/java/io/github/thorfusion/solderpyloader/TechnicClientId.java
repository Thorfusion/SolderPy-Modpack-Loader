package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;

/** Match Technic V3's per-pack sharing preference and the server it applies to. */
final class TechnicClientId {
    private TechnicClientId() {
    }

    static String resolve(LoaderConfig config, Path game) {
        return resolve(config, game, defaultDirectory());
    }

    static String resolve(LoaderConfig config, Path game, Path settingsDirectory) {
        // Technic exports using Loader delivery omit platform, since Technic owns no mods.
        if (config.clientId != null || config.apiUri == null || !"client".equals(config.target) ||
            (config.platform != null && !"technic".equals(config.platform))) {
            return config.clientId;
        }
        game = game.toAbsolutePath().normalize();
        return readClientId(settingsDirectory.resolve("settings.json"), game, config);
    }

    private static Path defaultDirectory() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path home = Paths.get(System.getProperty("user.home"));
        if (os.startsWith("mac")) {
            return home.resolve("Library/Application Support/technic");
        }
        if (os.startsWith("windows")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isEmpty()) {
                return Paths.get(appData, ".technic");
            }
        }
        return home.resolve(".technic");
    }

    private static String readClientId(Path settingsFile, Path game, LoaderConfig config) {
        try {
            Path parent = game.getParent();
            JsonObject settings = null;
            if (parent != null && parent.getParent() != null &&
                "modpacks".equalsIgnoreCase(parent.getFileName().toString())) {
                Path adjacent = parent.getParent().resolve("settings.json");
                if (!adjacent.equals(settingsFile)) {
                    JsonObject portable = read(adjacent);
                    if ("portable".equalsIgnoreCase(string(portable, "directory"))) {
                        settingsFile = adjacent;
                        settings = portable;
                    }
                }
            }
            if (settings == null) {
                settings = read(settingsFile);
            }
            String id = string(settings, "clientId");
            if (id == null || id.length() != 36 || !UUID.fromString(id).toString().equalsIgnoreCase(id)) {
                return null;
            }
            String directory = string(settings, "directory");
            if (directory == null && settings.has("directory") && !settings.get("directory").isJsonNull()) {
                return null;
            }
            Path root = directory == null || directory.isEmpty() || "portable".equalsIgnoreCase(directory)
                ? settingsFile.getParent() : Paths.get(directory);
            if (!root.isAbsolute()) {
                return null;
            }
            JsonObject store = read(root.resolve("installedPacks"));
            JsonObject packs = store == null ? null : store.getAsJsonObject("installedPacks");
            JsonObject pack = packs == null ? null : packs.getAsJsonObject(config.modpack);
            if (!config.modpack.equals(string(pack, "name"))) {
                return null;
            }
            JsonElement share = pack.get("sendClientId");
            if (share == null || !share.isJsonPrimitive() || !share.getAsJsonPrimitive().isBoolean() ||
                !share.getAsBoolean() || !game.equals(packDirectory(root, string(pack, "directory")))) {
                return null;
            }

            // A config bundled in a pack cannot redirect this installation's ID to another API.
            JsonObject cache = read(root.resolve("assets/packs").resolve(config.modpack).resolve("cache.json"));
            String solder = string(cache, "solder");
            if (!config.modpack.equals(string(cache, "name")) || solder == null) {
                return null;
            }
            URI api = URI.create(solder.endsWith("/") ? solder : solder + "/");
            return config.apiUri.equals(api) ? id : null;
        } catch (IOException | JsonParseException | IllegalArgumentException |
                 ClassCastException | SecurityException ignored) {
            // Missing or unreadable launcher metadata must never prevent an anonymous launch.
            return null;
        }
    }

    private static Path packDirectory(Path root, String raw) {
        if (raw == null) {
            return null;
        }
        String path = raw.replace('\\', '/');
        if (path.startsWith("%MODPACKS%/")) {
            return root.resolve("modpacks").resolve(path.substring("%MODPACKS%/".length())).normalize();
        }
        if (path.startsWith("launcher/")) {
            return root.resolve(path.substring("launcher/".length())).normalize();
        }
        return Paths.get(path).normalize();
    }

    private static JsonObject read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 4 * 1024 * 1024) {
            return null;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            return JsonSupport.GSON.fromJson(reader, JsonObject.class);
        }
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            ? value.getAsString() : null;
    }
}
