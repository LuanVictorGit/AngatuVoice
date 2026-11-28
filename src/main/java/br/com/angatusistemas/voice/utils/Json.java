package br.com.angatusistemas.voice.utils;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * Forgiving reads of the fields of a frame from the server: a field that is missing or of another type counts as absent,
 * so a newer or odd server never turns into an unexpected failure.
 *
 * @author Angatu Sistemas
 */
public final class Json {

    private Json() {
    }

    public static String text(JsonObject o, String key) {
        return o != null && o.get(key) instanceof JsonPrimitive value ? value.getAsString() : "";
    }

    public static long number(JsonObject o, String key) {
        return o != null && o.get(key) instanceof JsonPrimitive value && value.isNumber() ? value.getAsLong() : 0;
    }

    public static JsonObject object(JsonObject o, String key) {
        return o != null && o.get(key) instanceof JsonObject value ? value : null;
    }

    public static JsonArray array(JsonObject o, String key) {
        JsonElement value = o == null ? null : o.get(key);
        return value instanceof JsonArray found ? found : new JsonArray();
    }
}
