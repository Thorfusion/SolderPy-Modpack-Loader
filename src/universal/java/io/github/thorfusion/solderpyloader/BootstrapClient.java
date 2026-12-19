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

    BootstrapClient(LoaderConfig config, Path game) {
        this.config = config;
        clientId = TechnicClientId.resolve(config, game, TechnicClientId.settingsDirectory());
    }

    @Override
    public BootstrapManifest load(InstalledState previous, InstalledState next) throws IOException {
        verifyCapability();
        BootstrapManifest cached = null;
        if (previous != null && previous.signedManifest != null) {
            try {
                cached = verify(previous);
            } catch (LoaderException ignored) {
                // Fetch a full response if the key changed or the cached copy was edited.
            }
        }

        String etag = cached == null || previous.technicZipFallback ? null : previous.etag;
        BootstrapManifest current = fetchManifest(cached == null ? null : cached.build.version, etag, next);
        if (current != null) return current;
        next.etag = etag;
        next.signedManifest = previous.signedManifest;
        return cached;
    }

    @Override
    public BootstrapManifest verify(InstalledState state) {
        ManifestVerifier.verify(state.signedManifest, config.manifestVerification);
        BootstrapManifest manifest = BootstrapManifest.read(state.signedManifest, config);
        require(manifest.manifestHash != null && manifest.manifestHash.matches("[a-fA-F0-9]{64}"),
            "Invalid manifest hash");
        if (!"latest".equals(config.build) && !"recommended".equals(config.build)) {
            require(config.build.equals(manifest.build.version), "The signed build does not match the pinned version");
        }
        if (state.technicZipFallback) {
            require(canRetryTechnic() && manifest.applyTechnicZipFallback(),
                "HTTP 422. No required ZIP-only mod in the signed Technic build");
        }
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

    BootstrapManifest fetchManifest(String from, String etag, InstalledState next) throws IOException {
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
                next.signedManifest = JsonSupport.read(http.getInputStream(), JsonSupport.MANIFEST_LIMIT);
                next.technicZipFallback = fallback;
                next.etag = fallback ? null : http.getHeaderField("ETag");
                return verify(next);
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
}
