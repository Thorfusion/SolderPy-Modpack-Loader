package io.github.thorfusion.solderpyloader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.thorfusion.solderpyloader.LoaderConfig.ManifestVerification;

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class ManifestVerifier {
    static void requireConfigured(ManifestVerification pin) {
        require(pin != null, "Missing manifestVerification. Re-export or reinstall this modpack.");
        if (pin.parsedPublicKey == null) validateConfiguration(pin);
    }

    static void validateConfiguration(ManifestVerification pin) {
        require(pin.required && "SHA256withECDSA".equals(pin.algorithm) && "secp256r1".equals(pin.curve)
                && "X.509".equals(pin.publicKeyFormat) && "base64".equals(pin.encoding) && pin.publicKey != null,
            "Unsupported manifest verification settings");
        try {
            byte[] encoded = Base64.getDecoder().decode(pin.publicKey);
            require(("sha256:" + Hashes.sha256(encoded)).equals(pin.keyId), "keyId does not match publicKey");
            ECPublicKey key = (ECPublicKey) KeyFactory.getInstance("EC")
                .generatePublic(new X509EncodedKeySpec(encoded));
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec(pin.curve));
            ECParameterSpec expected = params.getParameterSpec(ECParameterSpec.class);
            ECParameterSpec actual = key.getParams();
            require(expected.getCurve().equals(actual.getCurve()) && expected.getOrder().equals(actual.getOrder())
                && expected.getGenerator().equals(actual.getGenerator()) && expected.getCofactor() == actual.getCofactor(),
                "Wrong manifest public key curve");
            pin.parsedPublicKey = key;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new LoaderException("Invalid manifest public key", e);
        }
    }

    static void verify(JsonObject manifest, ManifestVerification pin) {
        requireConfigured(pin);
        require(manifest != null && manifest.has("signature") && manifest.get("signature").isJsonObject(),
            "Missing manifest signature");
        JsonObject signature = manifest.getAsJsonObject("signature");
        require(pin.algorithm.equals(field(signature, "algorithm")) && pin.keyId.equals(field(signature, "key_id"))
            && pin.encoding.equals(field(signature, "encoding")), "Unexpected manifest signature or key");
        try {
            Signature verifier = Signature.getInstance(pin.algorithm);
            verifier.initVerify(pin.parsedPublicKey);
            verifier.update(canonicalPayload(manifest));
            require(verifier.verify(Base64.getDecoder().decode(field(signature, "value"))),
                "Manifest signature verification failed");
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new LoaderException("Manifest signature verification failed", e);
        }
    }

    private static String field(JsonObject object, String name) {
        JsonElement value = object.get(name);
        require(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(),
            "Incomplete signature");
        return value.getAsString();
    }

    // Match json.dumps(sort_keys=True, separators=(',', ':'), ensure_ascii=True).
    static byte[] canonicalPayload(JsonObject manifest) {
        StringBuilder out = new StringBuilder();
        append(out, manifest, true);
        return out.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void append(StringBuilder out, JsonElement value, boolean root) {
        if (value.isJsonObject()) {
            JsonObject object = value.getAsJsonObject();
            List<String> keys = new ArrayList<>(object.keySet());
            if (root) keys.remove("signature");
            keys.sort(ManifestVerifier::compareKeys);
            out.append('{');
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) out.append(',');
                String key = keys.get(i);
                quote(out, key);
                out.append(':');
                append(out, object.get(key), false);
            }
            out.append('}');
        } else if (value.isJsonArray()) {
            out.append('[');
            int i = 0;
            for (JsonElement item : value.getAsJsonArray()) {
                if (i++ > 0) out.append(',');
                append(out, item, false);
            }
            out.append(']');
        } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            quote(out, value.getAsString());
        } else {
            out.append(value);
        }
    }

    // Python sorts on Unicode code points. Java compares UTF-16 code units.
    private static int compareKeys(String a, String b) {
        for (int i = 0; i < a.length() && i < b.length();) {
            int left = a.codePointAt(i);
            int right = b.codePointAt(i);
            if (left != right) return Integer.compare(left, right);
            i += Character.charCount(left);
        }
        return Integer.compare(a.length(), b.length());
    }

    private static void quote(StringBuilder out, String text) {
        String quoted = JsonSupport.GSON.toJson(text);
        for (int i = 0; i < quoted.length(); i++) {
            char c = quoted.charAt(i);
            if (c < 127) out.append(c);
            else out.append("\\u").append(Integer.toHexString(0x10000 + c), 1, 5);
        }
    }
}
