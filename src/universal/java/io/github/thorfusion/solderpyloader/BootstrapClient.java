package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.file.Path;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class BootstrapClient implements ManifestSource {
    private final LoaderConfig config;
    private final String clientId;

    BootstrapClient(LoaderConfig config) {
        this(config, null);
    }

    BootstrapClient(LoaderConfig config, Path game) {
        this.config = config;
        clientId = game == null ? config.clientId
            : TechnicClientId.resolve(config, game, TechnicClientId.settingsDirectory());
    }

    @Override
    public BootstrapManifest load(InstalledState previous, InstalledState next, boolean compatible) throws IOException {
        verifyCapability();
        BootstrapManifest cached = null;
        if (compatible && previous.signedManifest != null) {
            try {
                cached = previousManifest(previous);
            } catch (LoaderException ignored) {
                // Fetch a full response if the key changed or the cached copy was edited.
            }
        }

        String etag = cached == null || previous.technicZipFallback ? null : previous.etag;
        ManifestResponse response = fetchManifest(cached == null ? null : cached.build.version, etag);
        if (response == null) {
            require(cached != null && etag != null, "Unexpected HTTP 304 without a verified manifest");
            next.etag = etag;
            next.signedManifest = previous.signedManifest;
            return cached;
        }
        next.signedManifest = response.json;
        next.technicZipFallback = response.fallback;
        next.etag = response.fallback ? null : response.etag;
        return response.manifest;
    }

    @Override
    public BootstrapManifest previousManifest(InstalledState state) {
        return parse(state.signedManifest, state.technicZipFallback);
    }

    private BootstrapManifest parse(JsonObject json, boolean fallback) {
        ManifestVerifier.verify(json, config.manifestVerification);
        BootstrapManifest manifest = JsonSupport.decode(json, BootstrapManifest.class);
        manifest.validate(config.modpack, config.target, config.source);
        require(manifest.manifestHash != null && manifest.manifestHash.matches("[a-fA-F0-9]{64}"),
            "Invalid manifest hash");
        if (!"latest".equals(config.build) && !"recommended".equals(config.build)) {
            require(config.build.equals(manifest.build.version), "The signed build does not match the pinned version");
        }
        if (fallback) {
            require(canRetryTechnic() && manifest.applyTechnicZipFallback(),
                "HTTP 422. No required ZIP-only mod in the signed Technic build");
        }
        manifest.applyConfiguredOwnership(config.launcherOwnedMemberships);
        return manifest;
    }

    void verifyCapability() throws IOException {
        ManifestVerifier.requireConfigured(config.manifestVerification);
        HttpURLConnection http = Http.open(config.apiUri);
        try {
            int status = http.getResponseCode();
            if (status != 200) throw statusError(status);
            JsonObject root = JsonSupport.read(http.getInputStream(), 1024 * 1024);
            require(root.has("capabilities") && root.get("capabilities").isJsonObject(),
                "Solder API did not return its capabilities");
            JsonObject features = root.getAsJsonObject("capabilities");
            JsonPrimitive yes = new JsonPrimitive(true);
            require(yes.equals(features.get("bootstrap_manifest")) && yes.equals(features.get("bootstrap_signatures"))
                && new JsonPrimitive(1).equals(features.get("bootstrap_schema")),
                "This server does not support signed bootstrap manifests");
        } finally {
            http.disconnect();
        }
    }

    ManifestResponse fetchManifest(String from, String etag) throws IOException {
        ManifestVerifier.requireConfigured(config.manifestVerification);
        boolean fallback = false;
        while (true) {
            HttpURLConnection http = Http.open(endpoint(from, fallback));
            try {
                boolean conditional = etag != null && etag.matches("(?:W/)?\"[^\"\\p{Cntrl}]{1,200}\"");
                if (conditional) http.setRequestProperty("If-None-Match", etag);
                int status = http.getResponseCode();
                if (status == 304 && conditional) return null;
                if (status == 404 && from != null) {
                    // The previous build may have been unpublished.
                    from = null;
                    etag = null;
                    continue;
                }
                if (status == 422 && !fallback && canRetryTechnic() && invalidManifest(http.getErrorStream())) {
                    fallback = true;
                    from = null;
                    etag = null;
                    continue;
                }
                if (status != 200) throw statusError(status);
                JsonObject json = JsonSupport.read(http.getInputStream(), JsonSupport.MANIFEST_LIMIT);
                return new ManifestResponse(json, parse(json, fallback), http.getHeaderField("ETag"), fallback);
            } finally {
                http.disconnect();
            }
        }
    }

    private URI endpoint(String from, boolean fallback) {
        String path = "modpack/" + encode(config.modpack) + "/" + encode(config.build)
            + "/bootstrap?target=" + config.target + "&source=" + config.source;
        if (config.platform != null) path += "&platform=" + config.platform;
        if (fallback || config.launcherOwnedMemberships != null) path += "&ownership=explicit";
        if (from != null) path += "&from=" + encode(from);
        if (clientId != null) path += "&cid=" + encode(clientId);
        return config.apiUri.resolve(path);
    }

    private boolean canRetryTechnic() {
        return "technic".equals(config.platform) && "client".equals(config.target)
            && config.launcherOwnedMemberships == null;
    }

    private boolean invalidManifest(InputStream body) {
        if (body == null) return false;
        try {
            JsonObject error = JsonSupport.read(body, 8192);
            return new JsonPrimitive("Invalid bootstrap manifest data").equals(error.get("error"));
        } catch (LoaderException | IOException e) {
            return false;
        }
    }

    private static LoaderException statusError(int status) throws IOException {
        String message = "Bootstrap manifest request failed with HTTP " + status;
        if (status >= 500 || status == 429 || status == 408) throw new IOException(message);
        return new LoaderException(message);
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    static class ManifestResponse {
        final JsonObject json;
        final BootstrapManifest manifest;
        final String etag;
        final boolean fallback;

        ManifestResponse(JsonObject json, BootstrapManifest manifest, String etag, boolean fallback) {
            this.json = json;
            this.manifest = manifest;
            this.etag = etag;
            this.fallback = fallback;
        }
    }
}
