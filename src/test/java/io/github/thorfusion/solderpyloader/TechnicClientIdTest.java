package io.github.thorfusion.solderpyloader;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TechnicClientIdTest {
    static final String ID = "3189d88b-910a-4bd5-b0ad-38a8aaac2fcd";
    @TempDir Path root;
    private Path game;
    private LoaderConfig config;

    @BeforeEach
    void setUp() throws IOException {
        game = Files.createDirectories(root.resolve("modpacks/pack"));
        config = new LoaderConfig();
        config.modpack = "pack";
        config.apiUri = URI.create("https://solder.example/site/api/");
        config.platform = "technic";
        config.target = "client";
        write(root.resolve("settings.json"), "{\"clientId\":\"" + ID + "\"}");
        installed(root, "%MODPACKS%\\pack", "true");
        cache(root, "https://solder.example/site/api");
    }

    @Test
    void followsDefaultPortableAndCustomInstallsForBothDeliveryModes() throws IOException {
        assertEquals(ID, TechnicClientId.resolve(config, game, root));
        config.platform = null;
        assertEquals(ID, TechnicClientId.resolve(config, game, root));
        Path system = root.resolve("profile/.technic");
        write(root.resolve("settings.json"), "{\"directory\":\"portable\",\"clientId\":\"" + ID + "\"}");
        assertEquals(ID, TechnicClientId.resolve(config, game, system));

        write(root.resolve("settings.json"), "{\"clientId\":\"00000000-0000-0000-0000-000000000000\"}");
        write(system.resolve("settings.json"), "{\"directory\":" +
            JsonSupport.GSON.toJson(root.toString()) + ",\"clientId\":\"" + ID + "\"}");
        installed(root, "launcher\\modpacks/pack", "true");
        assertEquals(ID, TechnicClientId.resolve(config, game, system));
        Path custom = Files.createDirectories(root.resolve("custom pack directory"));
        installed(root, custom.toString(), "true");
        assertEquals(ID, TechnicClientId.resolve(config, custom, system));
        assertNull(TechnicClientId.resolve(config, game, system));
    }

    @Test
    void requiresExactPackOptInAndCachedSolderApi() throws IOException {
        for (String consent : new String[]{"false", "null", "\"true\"", "1"}) {
            installed(root, "%MODPACKS%\\pack", consent);
            assertNull(TechnicClientId.resolve(config, game, root));
        }
        installed(root, "%MODPACKS%\\pack", "true");
        assertNull(TechnicClientId.resolve(config, root.resolve("modpacks/copy"), root));
        config.modpack = "other";
        assertNull(TechnicClientId.resolve(config, game, root));
        config.modpack = "pack";
        for (String api : new String[]{"https://other.example/site/api/", "https://solder.example/api/",
                "http://solder.example/site/api/", "https://solder.example:8443/site/api/"}) {
            cache(root, api);
            assertNull(TechnicClientId.resolve(config, game, root));
        }
        Files.delete(root.resolve("assets/packs/pack/cache.json"));
        assertNull(TechnicClientId.resolve(config, game, root));
    }

    @Test
    void explicitOverrideWinsAndOnlyTechnicApiClientsUseDiscovery() {
        config.clientId = "manual";
        assertEquals("manual", TechnicClientId.resolve(config, game, root));
        config.clientId = null;
        config.target = "server";
        assertNull(TechnicClientId.resolve(config, game, root));
        config.target = "client";
        config.platform = "prism";
        assertNull(TechnicClientId.resolve(config, game, root));
        config.platform = "technic";
        config.apiUri = null;
        assertNull(TechnicClientId.resolve(config, game, root));
    }

    @Test
    void corruptOrIncompleteLauncherFilesLeaveRequestsAnonymous() throws IOException {
        for (String malformed : new String[]{"", "{", "[]", "{\"clientId\":\"not-a-uuid\"}",
                "{\"clientId\":\"" + ID + "\",\"directory\":false}"}) {
            write(root.resolve("settings.json"), malformed);
            assertNull(TechnicClientId.resolve(config, game, root));
        }
        write(root.resolve("settings.json"), "{\"clientId\":\"" + ID + "\"}");
        write(root.resolve("installedPacks"), "{\"installedPacks\":[]}");
        assertNull(TechnicClientId.resolve(config, game, root));
    }

    static void installed(Path root, String directory, String consent) throws IOException {
        write(root.resolve("installedPacks"), "{\"installedPacks\":{\"pack\":{\"name\":\"pack\"," +
            "\"directory\":" + JsonSupport.GSON.toJson(directory) + ",\"sendClientId\":" + consent + "}}}");
    }

    static void cache(Path root, String api) throws IOException {
        write(root.resolve("assets/packs/pack/cache.json"), "{\"name\":\"pack\",\"solder\":\"" + api + "\"}");
    }

    static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, content.getBytes(StandardCharsets.UTF_8));
    }
}
