package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.UUID;

final class TechnicClientId {
    static Path settingsDirectory() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path home = Paths.get(System.getProperty("user.home"));
        if (os.startsWith("windows") && System.getenv("APPDATA") != null) {
            return Paths.get(System.getenv("APPDATA"), ".technic");
        }
        if (os.contains("mac")) return home.resolve("Library/Application Support/technic");
        return home.resolve(".technic");
    }

    static String resolve(LoaderConfig config, Path game, Path system) {
        if (config.clientId != null) return config.clientId;
        if (config.apiUri == null || !"client".equals(config.target)
                || (config.platform != null && !"technic".equals(config.platform))) return null;

        Path packs = game.toAbsolutePath().getParent();
        if (packs != null && packs.getParent() != null && "modpacks".equalsIgnoreCase(packs.getFileName().toString())) {
            Path portable = packs.getParent();
            if (!portable.equals(system)) {
                String id = read(config, game, portable, true);
                if (id != null) return id;
            }
        }
        return read(config, game, system, false);
    }

    private static String read(LoaderConfig config, Path game, Path settingsDir, boolean portable) {
        try {
            JsonObject settings = readFile(settingsDir, "settings.json");
            String directory = string(settings, "directory");
            if (portable && !"portable".equalsIgnoreCase(directory)) return null;
            Path root = settingsDir;
            if (directory != null && !directory.isEmpty() && !"portable".equalsIgnoreCase(directory)) {
                root = Paths.get(directory);
                if (!root.isAbsolute()) return null;
            }

            String slug = config.modpack;
            JsonObject packs = readFile(root, "installedPacks").getAsJsonObject("installedPacks");
            if (packs == null || !packs.has(slug)) return null;
            JsonObject pack = packs.getAsJsonObject(slug);
            if (!slug.equals(string(pack, "name")) || !new JsonPrimitive(true).equals(pack.get("sendClientId"))) {
                return null;
            }
            String location = string(pack, "directory");
            if (location == null) return null;
            location = location.replace('\\', '/');
            Path installed;
            if (location.startsWith("%MODPACKS%/")) {
                installed = root.resolve("modpacks").resolve(location.substring("%MODPACKS%/".length()));
            } else if (location.startsWith("launcher/")) {
                installed = root.resolve(location.substring("launcher/".length()));
            } else {
                installed = Paths.get(location);
            }
            if (!installed.isAbsolute() || !Files.isSameFile(game, installed)) return null;

            // Never send a launcher UUID to a different API named by a copied config.
            JsonObject cached = readFile(root, "assets/packs/" + slug + "/cache.json");
            String solder = string(cached, "solder");
            if (!slug.equals(string(cached, "name")) || solder == null) return null;
            URI api = PathSafety.url(solder.endsWith("/") ? solder : solder + "/");
            if (!config.apiUri.equals(api)) return null;
            String value = string(settings, "clientId");
            if (value == null || value.length() != 36) return null;
            UUID id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) && !id.equals(new UUID(0, 0)) ? value : null;
        } catch (IOException | RuntimeException ignored) {
            // Launcher files can be missing or in the middle of an update. Stay anonymous.
            return null;
        }
    }

    private static JsonObject readFile(Path root, String name) throws IOException {
        return JsonSupport.read(PathSafety.resolve(root, name), 4 * 1024 * 1024);
    }

    private static String string(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new LoaderException("Invalid Technic settings");
        }
        return value.getAsString();
    }
}
