package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

final class BootstrapClient implements ManifestSource {
    private static final int CONNECT_TIMEOUT_MILLIS = 15_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;
    private static final int MAX_JSON_BYTES = 16 * 1024 * 1024;
    private static final String USER_AGENT = "solderpy-loader/0.3.5";

    private final LoaderConfig config;
    private final String clientId;

    BootstrapClient(LoaderConfig config) {
        this(config, config.clientId);
    }

    BootstrapClient(LoaderConfig config, String clientId) {
        this.config = config;
        this.clientId = clientId;
    }

    public void verifyCapability() throws LoaderException {
        ManifestVerifier.requireConfigured(config.manifestVerification);
        Response response = get(config.apiUri, null, MAX_JSON_BYTES);
        if (response.status != 200) {
            throw statusError("Solder API discovery", response);
        }
        try {
            JsonObject root = JsonSupport.GSON.fromJson(response.body, JsonObject.class);
            JsonObject capabilities = root == null ? null : root.getAsJsonObject("capabilities");
            boolean supported = capabilities != null &&
                capabilities.has("bootstrap_manifest") &&
                capabilities.get("bootstrap_manifest").getAsBoolean() &&
                capabilities.has("bootstrap_signatures") &&
                capabilities.get("bootstrap_signatures").getAsBoolean() &&
                capabilities.has("bootstrap_schema") &&
                capabilities.get("bootstrap_schema").getAsInt() == 1;
            if (!supported) {
                throw new LoaderException(
                    "The Solder server does not advertise signed bootstrap schema 1");
            }
        } catch (JsonParseException e) {
            throw new LoaderException("Solder API discovery returned invalid JSON", e);
        } catch (RuntimeException e) {
            throw new LoaderException("Solder API discovery has invalid capability data", e);
        }
    }

    private URI manifestUri(String installedBuild, boolean explicitOwnership) throws LoaderException {
        StringBuilder url = new StringBuilder(config.apiUri.toASCIIString());
        url.append("modpack/").append(encode(config.modpack))
            .append('/').append(encode(config.build)).append("/bootstrap")
            .append("?target=").append(encode(config.target))
            .append("&source=").append(encode(config.source));
        if (config.platform != null) {
            url.append("&platform=").append(encode(config.platform));
        }
        if (explicitOwnership || config.launcherOwnedMemberships != null) {
            url.append("&ownership=explicit");
        }
        if (installedBuild != null) {
            url.append("&from=").append(encode(installedBuild));
        }
        if (clientId != null) {
            url.append("&cid=").append(encode(clientId));
        }

        return URI.create(url.toString());
    }

    public ManifestResponse fetchManifest(String installedBuild, String etag) throws LoaderException {
        boolean compare = installedBuild != null && !installedBuild.isEmpty();
        Response response = get(manifestUri(compare ? installedBuild : null, false), etag, MAX_JSON_BYTES);
        if (response.status == HttpURLConnection.HTTP_NOT_MODIFIED) {
            return ManifestResponse.notModified();
        }
        if (compare && (response.status == HttpURLConnection.HTTP_NOT_FOUND ||
            isTechnicManifestError(response))) {
            // A hidden or invalid comparison build need not invalidate the current build.
            response = get(manifestUri(null, false), null, MAX_JSON_BYTES);
        }
        boolean zipFallback = isTechnicManifestError(response);
        if (zipFallback) {
            // Older solder.py releases reject Technic-owned mods without a raw JAR MD5.
            // Ask for the signed full graph with ownership left to this client.
            response = get(manifestUri(null, true), null, MAX_JSON_BYTES);
        }
        if (response.status != HttpURLConnection.HTTP_OK) {
            throw statusError("Bootstrap manifest", response);
        }
        try {
            JsonObject signedManifest =
                JsonSupport.GSON.fromJson(response.body, JsonObject.class);
            BootstrapManifest manifest = verifiedManifest(signedManifest, zipFallback);
            if (zipFallback) {
                LoaderLog.info("Using signed Solder ZIPs for Technic mods without raw JAR hashes");
            }
            return ManifestResponse.modified(
                manifest, signedManifest, zipFallback ? null : validEtag(response.etag), zipFallback);
        } catch (JsonParseException e) {
            throw new LoaderException("Bootstrap manifest returned invalid JSON", e);
        }
    }

    private boolean isTechnicManifestError(Response response) {
        return response.status == 422 && "client".equals(config.target) &&
            "technic".equals(config.platform) && config.launcherOwnedMemberships == null &&
            response.body.contains("Invalid bootstrap manifest data");
    }

    private BootstrapManifest verifiedManifest(JsonObject signed, boolean zipFallback) throws LoaderException {
        ManifestVerifier.verify(signed, config.manifestVerification);
        BootstrapManifest manifest = JsonSupport.GSON.fromJson(signed, BootstrapManifest.class);
        manifest.validate(config.modpack, config.target, config.source);
        if (zipFallback) {
            if (!"client".equals(config.target) || !"technic".equals(config.platform) ||
                config.launcherOwnedMemberships != null || !manifest.applyTechnicZipFallback()) {
                throw new LoaderException("Bootstrap manifest request failed with HTTP 422. " +
                    "The signed manifest has no required ZIP-only Technic mods.");
            }
        }
        return manifest;
    }

    @Override
    public BootstrapManifest load(InstalledState previous, InstalledState next, boolean samePack)
        throws LoaderException {

        verifyCapability();
        BootstrapManifest cached = null;
        if (samePack && previous.signedManifest != null) {
            try {
                cached = previousManifest(previous);
            } catch (LoaderException | RuntimeException error) {
                LoaderLog.warn("The cached manifest signature is invalid; requesting a complete manifest");
            }
        }
        ManifestResponse response = fetchManifest(
            samePack ? previous.build : null, cached == null ? null : previous.etag);
        if (response.notModified) {
            if (cached == null) {
                throw new LoaderException("Server returned 304 but no verified cached manifest is available");
            }
            next.signedManifest = previous.signedManifest.deepCopy();
            next.etag = previous.etag;
            next.technicZipFallback = previous.technicZipFallback;
            return cached;
        }
        next.signedManifest = response.signedManifest.deepCopy();
        next.etag = response.etag;
        next.technicZipFallback = response.technicZipFallback;
        return response.manifest;
    }

    @Override
    public BootstrapManifest previousManifest(InstalledState previous) throws LoaderException {
        return verifiedManifest(previous.signedManifest, previous.technicZipFallback);
    }

    private static Response get(URI uri, String etag, int maxBytes) throws LoaderException {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
            connection.setReadTimeout(READ_TIMEOUT_MILLIS);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            if (etag != null && validEtag(etag) != null) {
                connection.setRequestProperty("If-None-Match", etag);
            }
            int status = connection.getResponseCode();
            InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] bytes = input == null ? new byte[0] : readLimited(input, maxBytes);
            return new Response(status, new String(bytes, StandardCharsets.UTF_8),
                connection.getHeaderField("ETag"));
        } catch (IOException e) {
            if (uri.getRawQuery() != null && uri.getRawQuery().contains("&cid=")) {
                // The exception itself may include the complete URL in debug traces.
                throw new LoaderException("HTTP request failed for " + uri.getPath() +
                    " (" + e.getClass().getSimpleName() + ")");
            }
            throw new LoaderException("HTTP request failed for " + uri, e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readLimited(InputStream input, int limit) throws IOException {
        try (InputStream source = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = source.read(buffer)) >= 0) {
                total += read;
                if (total > limit) {
                    throw new IOException("Response exceeds " + limit + " bytes");
                }
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static String encode(String value) throws LoaderException {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            throw new LoaderException("Could not encode bootstrap URL", e);
        }
    }

    private static String validEtag(String value) {
        if (value == null || value.length() > 200 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            return null;
        }
        return value;
    }

    private LoaderException statusError(String operation, Response response) {
        // Some proxies echo the request URL in their error pages.
        String body = clientId != null || response.body == null ? "" : response.body.trim();
        if (body.length() > 500) {
            body = body.substring(0, 500) + "...";
        }
        return new LoaderException(operation + " request failed with HTTP " + response.status +
            (body.isEmpty() ? "" : ": " + body));
    }

    static final class ManifestResponse {
        final boolean notModified;
        final BootstrapManifest manifest;
        final JsonObject signedManifest;
        final String etag;
        final boolean technicZipFallback;

        private ManifestResponse(
            boolean notModified, BootstrapManifest manifest, JsonObject signedManifest, String etag,
            boolean technicZipFallback) {

            this.notModified = notModified;
            this.manifest = manifest;
            this.signedManifest = signedManifest;
            this.etag = etag;
            this.technicZipFallback = technicZipFallback;
        }

        static ManifestResponse notModified() {
            return new ManifestResponse(true, null, null, null, false);
        }

        static ManifestResponse modified(
            BootstrapManifest manifest, JsonObject signedManifest, String etag, boolean technicZipFallback) {

            return new ManifestResponse(false, manifest, signedManifest, etag, technicZipFallback);
        }
    }

    private static final class Response {
        final int status;
        final String body;
        final String etag;

        Response(int status, String body, String etag) {
            this.status = status;
            this.body = body;
            this.etag = etag;
        }
    }
}
