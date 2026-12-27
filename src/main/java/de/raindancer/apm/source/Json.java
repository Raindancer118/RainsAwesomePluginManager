package de.raindancer.apm.source;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import de.raindancer.apm.util.Downloader;

/** Reads catalogue answers without trusting their shape: anything unexpected is a user facing error or absent. */
final class Json {

    private Json() {
    }

    static JsonObject object(String json, String catalogue, String what)
            throws Downloader.DownloadException {
        if (parse(json, catalogue, what) instanceof JsonObject object) {
            return object;
        }
        throw new Downloader.DownloadException(catalogue + " returned unexpected " + what + ".");
    }

    static JsonArray array(String json, String catalogue, String what)
            throws Downloader.DownloadException {
        if (parse(json, catalogue, what) instanceof JsonArray array) {
            return array;
        }
        throw new Downloader.DownloadException(catalogue + " returned unexpected " + what + ".");
    }

    private static JsonElement parse(String json, String catalogue, String what)
            throws Downloader.DownloadException {
        try {
            return JsonParser.parseString(json);
        } catch (JsonParseException e) {
            throw new Downloader.DownloadException(catalogue + " returned malformed " + what + ".", e);
        }
    }

    static String string(JsonObject object, String key) {
        return object != null && object.get(key) instanceof JsonElement element
                && element.isJsonPrimitive() ? element.getAsString() : null;
    }

    static long number(JsonObject object, String key, long fallback) {
        return object != null && object.get(key) instanceof JsonElement element
                && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()
                ? element.getAsLong() : fallback;
    }

    static JsonObject child(JsonObject object, String key) {
        return object != null && object.get(key) instanceof JsonObject child ? child : null;
    }

    static List<JsonObject> objects(JsonObject object, String key) {
        return object.get(key) instanceof JsonArray array ? objects(array) : List.of();
    }

    static List<JsonObject> objects(JsonArray array) {
        List<JsonObject> found = new ArrayList<>(array.size());
        for (JsonElement element : array) {
            if (element instanceof JsonObject object) {
                found.add(object);
            }
        }
        return found;
    }

    static List<String> strings(JsonObject object, String key) {
        List<String> values = new ArrayList<>();
        if (object != null && object.get(key) instanceof JsonArray array) {
            for (JsonElement element : array) {
                if (element.isJsonPrimitive()) {
                    values.add(element.getAsString());
                }
            }
        }
        return values;
    }

    static String queryEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static String pathEncode(String value) {
        return queryEncode(value).replace("+", "%20");
    }
}
