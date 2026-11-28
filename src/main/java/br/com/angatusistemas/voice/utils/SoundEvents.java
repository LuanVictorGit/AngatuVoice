package br.com.angatusistemas.voice.utils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The text of the per-event sound choices: which sound each notification plays and how loud, as the interface stores it.
 * Also the shape of the identifier of a sound file the person brought.
 *
 * @author Angatu Sistemas
 */
public final class SoundEvents {

    private static final int MAX_LENGTH = 16_000;
    private static final int MAX_EVENTS = 64;
    private static final int MAX_SOURCE = 80;
    private static final String CUSTOM = "custom:";
    private static final String DEFAULT = "default";
    private static final Set<String> FIELDS = Set.of("src", "volume");
    // Lower case only, because the file system of Windows does not tell two cases apart.
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");
    private static final Pattern EVENT = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,39}");
    // A sound of the app itself, by name or by path under its audio folder: no segment can be "." or "..".
    private static final Pattern PLATFORM = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]*(/[A-Za-z0-9][A-Za-z0-9_-]*){0,2}(\\.[a-z0-9]{1,5})?");
    private static final Pattern VOLUME = Pattern.compile("100|[1-9]?[0-9]");

    private SoundEvents() {
    }

    public static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static boolean valid(String text) {
        return parse(text).filter(events -> events.size() <= MAX_EVENTS
                && events.entrySet().stream().allMatch(SoundEvents::validEntry)).isPresent();
    }

    /* Every event that played the removed file goes back to the default sound, keeping its volume. */
    public static String withoutSound(String text, String id) {
        Optional<JsonObject> events = parse(text);
        if (events.isEmpty()) {
            return text;
        }
        JsonPrimitive removed = new JsonPrimitive(CUSTOM + id);
        boolean changed = false;
        for (Map.Entry<String, JsonElement> entry : events.get().entrySet()) {
            if (entry.getValue() instanceof JsonObject choice && removed.equals(choice.get("src"))) {
                choice.addProperty("src", DEFAULT);
                changed = true;
            }
        }
        return changed ? events.get().toString() : text;
    }

    private static Optional<JsonObject> parse(String text) {
        if (text == null || text.length() > MAX_LENGTH) {
            return Optional.empty();
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            // The page reads this with JSON.parse, which accepts none of Gson's shortcuts.
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = JsonParser.parseReader(reader);
            return reader.peek() == JsonToken.END_DOCUMENT && root instanceof JsonObject events
                    ? Optional.of(events) : Optional.empty();
        } catch (IOException | JsonParseException e) {
            return Optional.empty();
        }
    }

    private static boolean validEntry(Map.Entry<String, JsonElement> entry) {
        return EVENT.matcher(entry.getKey()).matches()
                && entry.getValue() instanceof JsonObject choice
                && choice.keySet().equals(FIELDS)
                && choice.get("src") instanceof JsonPrimitive source && source.isString() && validSource(source.getAsString())
                && choice.get("volume") instanceof JsonPrimitive volume && volume.isNumber()
                && VOLUME.matcher(volume.getAsString()).matches();
    }

    private static boolean validSource(String source) {
        if (source.startsWith(CUSTOM)) {
            return validId(source.substring(CUSTOM.length()));
        }
        // "default" and "off" are names like any other to the pattern.
        return source.length() <= MAX_SOURCE && PLATFORM.matcher(source).matches();
    }
}
