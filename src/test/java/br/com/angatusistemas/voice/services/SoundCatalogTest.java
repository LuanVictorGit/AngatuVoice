package br.com.angatusistemas.voice.services;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.utils.SoundEvents;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Keeps the sound names used by the interface, the catalogue in sounds.js and the files on disk in agreement: a name without a file plays nothing and raises no error. The settings list is drawn from that same catalogue, and the app must accept every choice it offers.
 *
 * @author Angatu Sistemas
 */
class SoundCatalogTest {
    private static final Path PUBLIC = Path.of("src/main/resources/public");
    private static final Path SCRIPTS = PUBLIC.resolve("scripts");
    private static final Pattern CATALOGUE_ENTRY = Pattern.compile("\\[\"(\\w+)\", \"[^\"]+\", \"(/assets/[^\"]+\\.mp3)\"\\]");
    private static final Pattern PLATFORM_FILE = Pattern.compile("\"/assets/(audio/[^\"]+\\.mp3)\"");
    private static final Pattern ALTERNATIVES_KEY = Pattern.compile("(?m)(?:^    |, )(\\w+): (?:\\[|JOIN|LEAVE)");
    private static final Pattern PLAY_CALL = Pattern.compile("AV\\.(?:sound|ringtone\\.start)\\(([^;\\n]*?)\\);");
    private static final Pattern QUOTED = Pattern.compile("\"(\\w+)\"");
    private static final Pattern LEAVE_CUE = Pattern.compile("rtc\\.leave\\(\"(\\w+)\"\\)");

    private static String script(String name) throws IOException {
        return Files.readString(SCRIPTS.resolve(name)).replace("\r\n", "\n");
    }

    private static Set<String> matches(Pattern pattern, String text) {
        Set<String> found = new TreeSet<>();
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) found.add(matcher.group(1));
        return found;
    }

    private static Set<String> events() throws IOException {
        Set<String> events = matches(CATALOGUE_ENTRY, script("sounds.js"));
        assertTrue(events.size() > 20, "the search stopped finding the catalogue: " + events);
        return events;
    }

    @Test
    void everyPlayedNameIsInTheCatalogue() throws IOException {
        Set<String> played = new TreeSet<>();
        try (Stream<Path> scripts = Files.list(SCRIPTS)) {
            for (Path file : scripts.toList()) {
                String text = Files.readString(file);
                played.addAll(matches(LEAVE_CUE, text));
                Matcher call = PLAY_CALL.matcher(text);
                while (call.find()) played.addAll(matches(QUOTED, call.group(1)));
            }
        }
        assertTrue(played.size() > 15, "the search stopped finding the calls: " + played);
        played.removeAll(events());
        assertEquals(Set.of(), played, "played but not in the catalogue of sounds.js");
    }

    @Test
    void alternativesBelongToCatalogueEvents() throws IOException {
        String sounds = script("sounds.js");
        String block = sounds.substring(sounds.indexOf("const ALTERNATIVES = {"), sounds.indexOf("const INSTRUMENTS"));
        Set<String> keys = matches(ALTERNATIVES_KEY, block);
        assertTrue(keys.size() > 10, "the search stopped finding the alternatives: " + keys);
        keys.removeAll(events());
        assertEquals(Set.of(), keys, "alternatives for events that do not exist");
    }

    @Test
    void catalogueAndFilesMatchExactly() throws IOException {
        Set<String> referenced = matches(PLATFORM_FILE, script("sounds.js"));
        Path assets = PUBLIC.resolve("assets");
        Set<String> onDisk = new TreeSet<>();
        try (Stream<Path> files = Files.walk(assets.resolve("audio"))) {
            files.filter(p -> p.toString().endsWith(".mp3")).forEach(p -> onDisk.add(assets.relativize(p).toString().replace('\\', '/')));
        }
        assertEquals(onDisk, referenced);
        assertTrue(Files.isRegularFile(assets.resolve("ringtone.mp3")), "the call song is missing");
    }

    @Test
    void theAppAcceptsEveryChoiceTheSettingsOffer() throws IOException {
        for (String event : events()) {
            for (String file : matches(PLATFORM_FILE, script("sounds.js"))) {
                // The setting stores the path inside the audio folder.
                String choice = "{\"" + event + "\":{\"src\":\"" + file.substring("audio/".length()) + "\",\"volume\":50}}";
                assertTrue(SoundEvents.valid(choice), "refused: " + choice);
            }
        }
    }
}
