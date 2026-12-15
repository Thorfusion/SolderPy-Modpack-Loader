package io.github.thorfusion.solderpyloader;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BootstrapIntegrationTest {
    @TempDir Path gameDirectory;

    @Test
    void apiSourceReverifiesCachedManifestsBeforeUsingNotModifiedResponses() throws Exception {
        byte[] jarBytes = "fixture".getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        KeyPair signingKey = ManifestSigningTestSupport.keyPair();
        BootstrapManifest original = manifest(server.getAddress().getPort(), jarBytes);
        FixtureHandler fixture = new FixtureHandler(jarBytes, ManifestSigningTestSupport.jsonBytes(
            ManifestSigningTestSupport.sign(
                JsonSupport.GSON.toJsonTree(original).getAsJsonObject(), signingKey)));
        server.createContext("/", fixture);
        server.start();
        try {
            Path configFile = gameDirectory.resolve("loader.json");
            Files.write(configFile, ("{\"api\":\"http://127.0.0.1:" + server.getAddress().getPort() +
                "/api/\",\"modpack\":\"pack\",\"target\":\"client\",\"manifestVerification\":" +
                ManifestSigningTestSupport.configurationJson(signingKey) + "}")
                .getBytes(StandardCharsets.UTF_8));
            BootstrapClient client = new BootstrapClient(LoaderConfig.load(configFile));
            InstalledState first = new InstalledState();
            BootstrapManifest fetched = client.load(new InstalledState(), first, false);
            first.build = fetched.build.version;
            InstalledState second = new InstalledState();

            BootstrapManifest cached = client.load(first, second, true);

            assertEquals(1, fixture.notModifiedResponses.get());
            assertEquals(fetched.manifestHash, cached.manifestHash);
            assertEquals(first.etag, second.etag);
            assertEquals(first.signedManifest, second.signedManifest);

            first.signedManifest.getAsJsonObject("build").addProperty("version", "tampered");
            InstalledState repaired = new InstalledState();
            BootstrapManifest refreshed = client.load(first, repaired, true);

            assertEquals("1.0", refreshed.build.version);
            assertEquals(1, fixture.notModifiedResponses.get());
            ManifestVerifier.verify(repaired.signedManifest, LoaderConfig.load(configFile).manifestVerification);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void serverRestartFollowsLatestAndReplacesThePreviousBuild() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        KeyPair key = ManifestSigningTestSupport.keyPair();
        FixtureHandler first = serverRelease(port, key, "1.0");
        FixtureHandler second = serverRelease(port, key, "2.0");
        AtomicReference<FixtureHandler> latest = new AtomicReference<FixtureHandler>(first);
        server.createContext("/", exchange -> latest.get().handle(exchange));
        server.start();
        try {
            RuntimePaths paths = new RuntimePaths(gameDirectory, gameDirectory.resolve("mods/loader.jar"));
            Files.createDirectories(paths.configFile().getParent());
            Files.write(paths.configFile(), ("{\"api\":\"http://127.0.0.1:" + port +
                "/api/\",\"modpack\":\"pack\",\"build\":\"latest\",\"target\":\"server\"," +
                "\"manifestVerification\":" + ManifestSigningTestSupport.configurationJson(key) + "}")
                .getBytes(StandardCharsets.UTF_8));
            new BootstrapEngine(paths, LoaderConfig.load(paths.configFile())).run();
            assertEquals("target=server&source=hybrid", first.manifestQuery);
            Path oldJar = gameDirectory.resolve("mods/example-1.0.jar");
            assertArrayEquals(first.jar, Files.readAllBytes(oldJar));

            latest.set(second);
            new BootstrapEngine(paths, LoaderConfig.load(paths.configFile())).run();

            assertEquals("target=server&source=hybrid&from=1.0", second.manifestQuery);
            assertFalse(Files.exists(oldJar));
            String newJar = "mods/example-2.0.jar";
            assertArrayEquals(second.jar, Files.readAllBytes(gameDirectory.resolve(newJar)));
            InstalledState installed = InstalledState.load(paths.dataDirectory());
            assertEquals("2.0", installed.build);
            InstalledState.Receipt receipt = installed.receipts.get("example");
            assertEquals("2.0", receipt.version);
            assertEquals(md5(second.jar), receipt.hashes.get(newJar));
            assertEquals("latest", LoaderConfig.load(paths.configFile()).build);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesMissingComparisonBuildWithAnUnconditionalSignedManifest() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        KeyPair signingKey = ManifestSigningTestSupport.keyPair();
        byte[] body = ManifestSigningTestSupport.jsonBytes(ManifestSigningTestSupport.sign(
            JsonSupport.GSON.toJsonTree(manifest(port, new byte[] {1})).getAsJsonObject(), signingKey));
        List<String> queries = Collections.synchronizedList(new ArrayList<String>());
        List<String> etags = Collections.synchronizedList(new ArrayList<String>());
        server.createContext("/api/modpack/pack/recommended/bootstrap", exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            queries.add(query);
            etags.add(exchange.getRequestHeaders().getFirst("If-None-Match"));
            if (query.contains("&from=")) {
                FixtureHandler.send(exchange, 404, "application/json",
                    "{\"error\":\"Comparison build does not exist\"}".getBytes(StandardCharsets.UTF_8));
            } else {
                exchange.getResponseHeaders().set("ETag", "\"full\"");
                FixtureHandler.send(exchange, 200, "application/json", body);
            }
        });
        server.start();
        try {
            LoaderConfig config = new LoaderConfig();
            config.apiUri = URI.create("http://127.0.0.1:" + port + "/api/");
            config.modpack = "pack";
            config.target = "client";
            config.platform = "modrinth";
            config.launcherOwnedMemberships = Collections.emptyList();
            config.clientId = "client+id";
            config.manifestVerification = ManifestSigningTestSupport.configuration(signingKey);
            BootstrapClient client = new BootstrapClient(config);

            BootstrapClient.ManifestResponse response = client.fetchManifest("old build", "\"old\"");

            String options = "target=client&source=hybrid&platform=modrinth&ownership=explicit";
            assertEquals(Arrays.asList(options + "&from=old%20build&cid=client%2Bid",
                options + "&cid=client%2Bid"), queries);
            assertEquals(Arrays.asList("\"old\"", null), etags);
            assertEquals("1.0", response.manifest.build.version);
            assertEquals("\"full\"", response.etag);

            config.manifestVerification = ManifestSigningTestSupport.configuration(
                ManifestSigningTestSupport.keyPair());
            LoaderException error = assertThrows(LoaderException.class,
                () -> client.fetchManifest("old build", "\"old\""));
            assertTrue(error.getMessage().contains("signature"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stopsAfterOneRetryWhenTheRequestedBuildIsAlsoMissing() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            FixtureHandler.send(exchange, 404, "text/plain", "missing".getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            LoaderConfig config = new LoaderConfig();
            config.apiUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/");
            config.modpack = "pack";
            BootstrapClient client = new BootstrapClient(config);
            LoaderException error = assertThrows(LoaderException.class,
                () -> client.fetchManifest("old", null));
            assertTrue(error.getMessage().contains("HTTP 404"));
            assertEquals(2, requests.get());

            assertThrows(LoaderException.class, () -> client.fetchManifest(null, null));
            assertEquals(3, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fetchesVerifiesAndCommitsRawJar() throws Exception {
        byte[] jarBytes = "not-a-real-jar-but-verified".getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        BootstrapManifest manifest = manifest(port, jarBytes);
        KeyPair signingKey = ManifestSigningTestSupport.keyPair();
        byte[] manifestBytes = ManifestSigningTestSupport.jsonBytes(
            ManifestSigningTestSupport.sign(
                JsonSupport.GSON.toJsonTree(manifest).getAsJsonObject(), signingKey));
        FixtureHandler fixture = new FixtureHandler(jarBytes, manifestBytes);
        server.createContext("/", fixture);
        server.start();
        try {
            Path configFile = gameDirectory.resolve("loader.json");
            String configJson = "{\"api\":\"http://127.0.0.1:" + port +
                "/api/\",\"modpack\":\"pack\",\"source\":\"hybrid\"," +
                "\"platform\":\"modrinth\"," +
                "\"launcherOwnedMemberships\":[2]," +
                "\"manifestVerification\":" +
                ManifestSigningTestSupport.configurationJson(signingKey) + "}";
            Files.write(configFile, configJson.getBytes(StandardCharsets.UTF_8));
            LoaderConfig config = LoaderConfig.load(configFile);
            config.resolveTarget("client");
            BootstrapClient client = new BootstrapClient(config);

            client.verifyCapability();
            BootstrapClient.ManifestResponse response = client.fetchManifest(null, null);
            assertEquals("1.0", response.manifest.build.version);
            assertEquals("\"fixture-etag\"", response.etag);
            assertEquals(
                "target=client&source=hybrid&platform=modrinth&ownership=explicit",
                fixture.manifestQuery);

            InstalledState next = new InstalledState();
            Path data = gameDirectory.resolve(".solderpy-loader");
            Installer installer = new Installer(gameDirectory, data, config.limits);
            installer.reconcile(
                Collections.singletonList(response.manifest.packages.get(0)),
                new InstalledState(), next);

            Path installedJar = gameDirectory.resolve("mods/example-1.0.jar");
            assertArrayEquals(jarBytes, Files.readAllBytes(installedJar));
            assertTrue(Files.isRegularFile(data.resolve("state.json")));

            FileTime existingTimestamp = FileTime.fromMillis(1_700_000_000_000L);
            Files.setLastModifiedTime(installedJar, existingTimestamp);
            installer.reconcile(
                Collections.singletonList(response.manifest.packages.get(0)),
                new InstalledState(), new InstalledState());
            assertEquals(existingTimestamp, Files.getLastModifiedTime(installedJar));
            assertArrayEquals(jarBytes, Files.readAllBytes(installedJar));

            InstalledState installed = InstalledState.load(data);
            assertFalse(installed.receipts.get("example").hashes.isEmpty());
            assertEquals(md5(jarBytes),
                installed.receipts.get("example").hashes.get("mods/example-1.0.jar"));
            assertTrue(installer.isInstalledStateIntact(
                Collections.singletonList(response.manifest.packages.get(0)), installed));
            int downloadsBeforeReuse = fixture.fileRequests.get();
            installer.reconcile(
                Collections.singletonList(response.manifest.packages.get(0)),
                installed, new InstalledState());
            assertEquals(downloadsBeforeReuse, fixture.fileRequests.get());
            assertEquals(existingTimestamp, Files.getLastModifiedTime(installedJar));

            Files.write(installedJar, "locally-modified".getBytes(StandardCharsets.UTF_8));
            assertFalse(installer.isInstalledStateIntact(
                Collections.singletonList(response.manifest.packages.get(0)), installed));

            installer.reconcile(
                Collections.singletonList(response.manifest.packages.get(0)),
                installed, new InstalledState());

            assertArrayEquals(jarBytes, Files.readAllBytes(installedJar));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsAManifestForADifferentDownloadSource() throws Exception {
        BootstrapManifest manifest = manifest(1234, new byte[] {1});
        manifest.source = "solder";

        assertThrows(LoaderException.class,
            () -> manifest.validate("pack", "client", "hybrid"));
    }

    @Test
    void acceptsProviderFallbacksWhenSolderApiOwnsThePackage() throws Exception {
        BootstrapManifest manifest = manifest(1234, new byte[] {1});
        manifest.source = "solder";
        BootstrapManifest.DownloadSource provider = new BootstrapManifest.DownloadSource();
        provider.provider = "modrinth";
        provider.url = "https://cdn.modrinth.com/example.jar";
        manifest.packages.get(0).download.sources.add(provider);

        manifest.validate("pack", "client", "solder");

        assertEquals("modrinth",
            manifest.packages.get(0).download.sources.get(0).provider);
    }

    @Test
    void treatsAnOlderSchemaOneManifestAsHybrid() throws Exception {
        BootstrapManifest manifest = manifest(1234, new byte[] {1});
        manifest.source = null;

        manifest.validate("pack", "client", "hybrid");

        assertEquals("hybrid", manifest.source);
    }

    @Test
    void rejectsAnUnknownPackageInstallOwner() throws Exception {
        BootstrapManifest manifest = manifest(1234, new byte[] {1});
        manifest.packages.get(0).installOwner = "someone-else";

        assertThrows(LoaderException.class,
            () -> manifest.validate("pack", "client", "hybrid"));
    }

    @Test
    void derivesInstallOwnerForAnOlderSchemaOneManifest() throws Exception {
        BootstrapManifest manifest = manifest(1234, new byte[] {1});
        manifest.packages.get(0).installOwner = null;

        manifest.validate("pack", "client", "hybrid");

        assertEquals("loader", manifest.packages.get(0).installOwner);
        assertTrue(manifest.packages.get(0).bootstrapManaged);
    }

    @Test
    void defaultsOlderSchemaOnePackagesToLaunchEnforcement() throws Exception {
        BootstrapManifest.Package item = manifest(1234, new byte[] {1}).packages.get(0);

        assertTrue(item.enforcesOnLaunch());
        BootstrapManifest.Package disabled = JsonSupport.GSON.fromJson(
            "{\"enforce\":false}", BootstrapManifest.Package.class);
        assertFalse(disabled.enforcesOnLaunch());
    }

    @Test
    void defaultsUpdatePoliciesOffAndReadsApiRequirements() {
        BootstrapManifest older = JsonSupport.GSON.fromJson(
            "{}", BootstrapManifest.class);
        BootstrapManifest strict = JsonSupport.GSON.fromJson(
            "{\"update_policy\":{" +
                "\"remove_unlisted_mod_files\":true," +
                "\"always_hash_files\":true}}",
            BootstrapManifest.class);

        assertFalse(older.removesUnlistedModFiles());
        assertFalse(older.alwaysHashesFiles());
        assertFalse(older.requiresFullHashing(false));
        assertTrue(older.requiresFullHashing(true));
        assertTrue(strict.removesUnlistedModFiles());
        assertTrue(strict.alwaysHashesFiles());
        assertTrue(strict.requiresFullHashing(false));
    }

    private static FixtureHandler serverRelease(int port, KeyPair key, String version) throws Exception {
        byte[] jar = ("server mod " + version).getBytes(StandardCharsets.UTF_8);
        BootstrapManifest release = manifest(port, jar);
        release.target = "server";
        release.build.version = version;
        release.manifestHash = repeat(version.charAt(0), 64);
        BootstrapManifest.Package item = release.packages.get(0);
        item.version = version;
        item.download.path = "mods/example-" + version + ".jar";
        release.selectionPolicy.requiredMemberships.add(item.membershipId);
        release.selectionPolicy.defaultMemberships.add(item.membershipId);
        byte[] signed = ManifestSigningTestSupport.jsonBytes(ManifestSigningTestSupport.sign(
            JsonSupport.GSON.toJsonTree(release).getAsJsonObject(), key));
        return new FixtureHandler(jar, signed, "latest", "\"" + version + "\"");
    }

    private static BootstrapManifest manifest(int port, byte[] jarBytes) throws Exception {
        BootstrapManifest manifest = new BootstrapManifest();
        manifest.schema = "solder.py/bootstrap";
        manifest.schemaVersion = 1;
        manifest.modpack = new BootstrapManifest.Modpack();
        manifest.modpack.slug = "pack";
        manifest.modpack.name = "Pack";
        manifest.build = new BootstrapManifest.Build();
        manifest.build.version = "1.0";
        manifest.target = "client";
        manifest.source = "hybrid";
        manifest.optionalMode = new BootstrapManifest.OptionalMode();
        manifest.optionalMode.name = "basic";
        manifest.selectionPolicy = new BootstrapManifest.SelectionPolicy();
        manifest.manifestHash = repeat('a', 64);

        BootstrapManifest.Package item = new BootstrapManifest.Package();
        item.id = 1;
        item.membershipId = 2;
        item.name = "example";
        item.version = "1.0";
        item.bootstrapManaged = true;
        item.selection = new BootstrapManifest.Selection();
        item.selection.state = 0;
        item.download = new BootstrapManifest.Download();
        item.download.url = "http://127.0.0.1:" + port + "/files/example.jar";
        item.download.md5 = md5(jarBytes);
        item.download.filesize = (long) jarBytes.length;
        item.download.format = "jar";
        item.download.path = "mods/example-1.0.jar";
        manifest.packages = Collections.singletonList(item);
        return manifest;
    }

    private static String md5(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(bytes);
        StringBuilder value = new StringBuilder();
        for (byte item : digest) {
            value.append(String.format(Locale.ROOT, "%02x", item & 0xff));
        }
        return value.toString();
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            result.append(value);
        }
        return result.toString();
    }

    private static final class FixtureHandler implements HttpHandler {
        private final byte[] jar;
        private final byte[] manifest;
        private final String selector;
        private final String etag;
        private final AtomicInteger fileRequests = new AtomicInteger();
        private final AtomicInteger notModifiedResponses = new AtomicInteger();
        private volatile String manifestQuery;

        private FixtureHandler(byte[] jar, byte[] manifest) {
            this(jar, manifest, "recommended", "\"fixture-etag\"");
        }

        private FixtureHandler(byte[] jar, byte[] manifest, String selector, String etag) {
            this.jar = jar;
            this.manifest = manifest;
            this.selector = selector;
            this.etag = etag;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if ("/api/".equals(path)) {
                send(exchange, 200, "application/json",
                    ("{\"capabilities\":{\"bootstrap_manifest\":true," +
                        "\"bootstrap_signatures\":true,\"bootstrap_schema\":1}}"
                    ).getBytes(StandardCharsets.UTF_8));
            } else if (("/api/modpack/pack/" + selector + "/bootstrap").equals(path)) {
                if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                    notModifiedResponses.incrementAndGet();
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                    return;
                }
                manifestQuery = exchange.getRequestURI().getRawQuery();
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("ETag", etag);
                send(exchange, 200, "application/json", manifest);
            } else if ("/files/example.jar".equals(path)) {
                fileRequests.incrementAndGet();
                send(exchange, 200, "application/octet-stream", jar);
            } else {
                send(exchange, 404, "text/plain", "missing".getBytes(StandardCharsets.UTF_8));
            }
        }

        private static void send(HttpExchange exchange, int status, String type, byte[] body)
            throws IOException {
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        }
    }
}
