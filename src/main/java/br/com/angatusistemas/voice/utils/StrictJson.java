package br.com.angatusistemas.voice.utils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.Optional;

/**
 * Reads one JSON object the way the page does, with none of the shortcuts Gson accepts, so what is stored here is always
 * readable there.
 *
 * @author Angatu Sistemas
 */
public final class StrictJson {

    private StrictJson() {
    }

    public static Optional<JsonObject> object(String text, int maxLength) {
        if (text == null || text.length() > maxLength) {
            return Optional.empty();
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = JsonParser.parseReader(reader);
            return reader.peek() == JsonToken.END_DOCUMENT && root instanceof JsonObject found
                    ? Optional.of(found) : Optional.empty();
        } catch (IOException | JsonParseException e) {
            return Optional.empty();
        }
    }
}
