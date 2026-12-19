package io.github.thorfusion.solderpyloader;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static io.github.thorfusion.solderpyloader.LoaderException.require;

final class JsonSupport {
    static final int MANIFEST_LIMIT = 16 * 1024 * 1024;
    // Signed responses can distinguish an absent property from an explicit null.
    static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls()
        .setStrictness(Strictness.STRICT).create();

    static JsonObject read(Path path, int limit) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            return read(input, limit);
        }
    }

    static JsonObject read(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] block = new byte[16384];
        int n;
        while ((n = input.read(block)) != -1) {
            require(n <= limit - bytes.size(), "JSON document exceeds the size limit");
            bytes.write(block, 0, n);
        }
        String text = StandardCharsets.UTF_8.newDecoder()
            .decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement value = readValue(reader, 0);
            require(value.isJsonObject() && reader.peek() == JsonToken.END_DOCUMENT,
                "Expected one JSON object");
            return value.getAsJsonObject();
        } catch (com.google.gson.JsonParseException | IOException e) {
            throw new LoaderException("Invalid JSON", e);
        }
    }

    private static JsonElement readValue(JsonReader reader, int depth) throws IOException {
        require(depth <= 80, "JSON document is nested too deeply");
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                JsonObject object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    require(!object.has(name), "Duplicate JSON property");
                    object.add(name, readValue(reader, depth + 1));
                }
                reader.endObject();
                return object;
            case BEGIN_ARRAY:
                JsonArray array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) array.add(readValue(reader, depth + 1));
                reader.endArray();
                return array;
            default:
                return JsonParser.parseReader(reader);
        }
    }

    static <T> T decode(JsonObject json, Class<T> type) {
        try {
            return GSON.fromJson(json, type);
        } catch (RuntimeException e) {
            throw new LoaderException("Invalid " + type.getSimpleName() + " data", e);
        }
    }
}
