package br.com.angatusistemas.voicerelay.utils;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Typed reading of the fields of a request from an app. A field of the wrong type counts as absent, so nothing an app
 * sends turns into an unexpected failure.
 *
 * @author Angatu Sistemas
 */
public final class Fields {

    private Fields() {
    }

    public static String text(JsonObject o, String key) {
        JsonElement el = o == null ? null : o.get(key);
        return el != null && el.isJsonPrimitive() ? el.getAsString() : "";
    }

    // Present only when the app sent a string: an update leaves alone whatever was not sent.
    public static Optional<String> optionalText(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? Optional.of(el.getAsString()) : Optional.empty();
    }

    public static boolean has(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && !el.isJsonNull();
    }

    public static boolean flag(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() && el.getAsBoolean();
    }

    public static Optional<Boolean> optionalFlag(JsonObject o, String key) {
        JsonElement el = o.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean() ? Optional.of(el.getAsBoolean()) : Optional.empty();
    }

    public static OptionalLong number(JsonObject o, String key) {
        JsonElement el = o.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(el.getAsLong());
        } catch (NumberFormatException e) {
            return OptionalLong.empty();
        }
    }

    public static long number(JsonObject o, String key, long fallback) {
        return number(o, key).orElse(fallback);
    }

    // The distinct strings of an array, in order; reading stops one past the maximum, so the caller can refuse the excess.
    public static List<String> strings(JsonObject o, String key, int max) {
        JsonElement el = o.get(key);
        if (el == null || !el.isJsonArray()) {
            return List.of();
        }
        JsonArray array = el.getAsJsonArray();
        Set<String> found = new LinkedHashSet<>();
        for (JsonElement item : array) {
            if (item.isJsonPrimitive()) {
                found.add(item.getAsString());
            }
            if (found.size() > max) {
                break;
            }
        }
        return List.copyOf(found);
    }
}
