package br.com.angatusistemas.voice.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.utils.NotifyRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Who may connect to a voice channel by roles and defaults, which channels stop existing when the spaces change, and
 * which conversations may announce a message.
 *
 * @author Angatu Sistemas
 */
class SpaceDirectoryTest {

    private static final String SPACE = "s_00000000000000aa";
    private static final String TEXT = "c_00000000000000a1";
    private static final String VOICE = "c_00000000000000a2";

    @Test
    void connectingFollowsTheOwnerTheDefaultsAndTheRoles() {
        SpaceDirectory.replace(array(view(128, 128)));
        SpaceDirectory.Space space = SpaceDirectory.space(SPACE).orElseThrow();
        Set<String> allowed = SpaceDirectory.allowedToConnect(space, array("{\"id\":\"owner\",\"roles\":[]}",
                "{\"id\":\"dj\",\"roles\":[\"r_00000001\",\"r_gone\"]}", "{\"id\":\"mod\",\"roles\":[\"r_00000002\"]}",
                "{\"id\":\"plain\",\"roles\":[]}"));
        assertEquals(Set.of("owner", "dj"), allowed);
        assertFalse(SpaceDirectory.mayConnect(VOICE));
        SpaceDirectory.put(object(view(896, 896)));
        assertTrue(SpaceDirectory.mayConnect(VOICE));
        assertFalse(SpaceDirectory.mayConnect(TEXT), "a text channel has no call");
    }

    @Test
    void channelsThatDisappearAreReported() {
        SpaceDirectory.replace(array(view(896, 896)));
        String smaller = "{\"id\":\"" + SPACE + "\",\"channels\":[{\"id\":\"" + TEXT + "\",\"name\":\"geral\",\"type\":\"text\"}]}";
        assertEquals(Set.of(VOICE), SpaceDirectory.put(object(smaller)).orElseThrow());
        assertEquals(Set.of(TEXT), SpaceDirectory.remove(SPACE));
        assertTrue(SpaceDirectory.views().isEmpty());
        assertTrue(SpaceDirectory.put(object("{\"id\":\"not-a-space\"}")).isEmpty());
    }

    @Test
    void theConversationsChoiceWinsOverItsSpacesAndEverythingElseIsAnnounced() {
        String rules = "{\"" + SPACE + "\":\"none\",\"" + TEXT + "\":\"mentions\"}";
        assertFalse(NotifyRules.allows(rules, TEXT, SPACE, false));
        assertTrue(NotifyRules.allows(rules, TEXT, SPACE, true));
        assertFalse(NotifyRules.allows(rules, VOICE, SPACE, true));
        assertTrue(NotifyRules.allows(rules, "publico", "", false));
        assertTrue(NotifyRules.allows("not json", TEXT, SPACE, false));
    }

    private static String view(int mine, int defaults) {
        return "{\"id\":\"" + SPACE + "\",\"name\":\"Turma\",\"owner\":\"owner\",\"defaultPermissions\":" + defaults
                + ",\"channels\":[{\"id\":\"" + TEXT + "\",\"name\":\"geral\",\"type\":\"text\"},{\"id\":\"" + VOICE
                + "\",\"name\":\"Voz\",\"type\":\"voice\"}],\"roles\":[{\"id\":\"r_00000001\",\"permissions\":256},"
                + "{\"id\":\"r_00000002\",\"permissions\":64}],\"me\":{\"permissions\":" + mine + "}}";
    }

    private static JsonObject object(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    private static JsonArray array(String... items) {
        JsonArray array = new JsonArray();
        for (String item : items) {
            array.add(object(item));
        }
        return array;
    }
}
