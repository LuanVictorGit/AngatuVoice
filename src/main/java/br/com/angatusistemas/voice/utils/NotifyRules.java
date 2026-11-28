package br.com.angatusistemas.voice.utils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Which conversations may show a notification, as the interface stores it: a level for a conversation or for a whole
 * space, the conversation's own winning over its space's.
 *
 * @author Angatu Sistemas
 */
public final class NotifyRules {

    public static final String ALL = "all";
    public static final String MENTIONS = "mentions";
    public static final String NONE = "none";
    private static final int MAX_LENGTH = 32_000;
    private static final Set<String> LEVELS = Set.of(ALL, MENTIONS, NONE);
    private static final Pattern KEY = Pattern.compile(Ids.CHAT.pattern() + "|" + Ids.SPACE.pattern());

    private NotifyRules() {
    }

    public static boolean valid(String text) {
        return StrictJson.object(text, MAX_LENGTH)
                .filter(rules -> rules.entrySet().stream().allMatch(NotifyRules::validEntry)).isPresent();
    }

    // The space is empty for a conversation that belongs to none.
    public static boolean allows(String text, String chat, String space, boolean mentioned) {
        Optional<JsonObject> rules = StrictJson.object(text, MAX_LENGTH);
        String level = rules.flatMap(found -> level(found, chat))
                .or(() -> rules.flatMap(found -> level(found, space)))
                .orElse(ALL);
        return switch (level) {
            case NONE -> false;
            case MENTIONS -> mentioned;
            default -> true;
        };
    }

    private static Optional<String> level(JsonObject rules, String key) {
        return rules.get(key) instanceof JsonPrimitive level && level.isString() ? Optional.of(level.getAsString()) : Optional.empty();
    }

    private static boolean validEntry(Map.Entry<String, JsonElement> entry) {
        return KEY.matcher(entry.getKey()).matches() && entry.getValue() instanceof JsonPrimitive level && level.isString()
                && LEVELS.contains(level.getAsString());
    }
}
