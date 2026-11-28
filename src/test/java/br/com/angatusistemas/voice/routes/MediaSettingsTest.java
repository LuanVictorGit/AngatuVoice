package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.voice.entities.Setting;
import br.com.angatusistemas.voice.utils.AppDirs;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The camera and sound-choice settings against the real server, and what is left of the removed sound wheel: nothing
 * answers, and what an older version stored is ignored.
 *
 * @author Angatu Sistemas
 */
class MediaSettingsTest {

    private static TestServer server;

    @BeforeAll
    static void boot() throws Exception {
        server = TestServer.start();
    }

    @BeforeEach
    void defaults() {
        for (String key : List.of("video.camera", "video.cameraQuality", "video.receiveCameras", "sounds.events")) {
            Saveable.deleteById(Setting.class, key);
        }
    }

    @Test
    void theCameraStartsOnTheDefaultDeviceAndIsNeverStoredAsOn() throws Exception {
        JsonObject settings = settings();
        assertEquals("", settings.get("video.camera").getAsString());
        assertEquals("auto", settings.get("video.cameraQuality").getAsString());
        assertEquals("true", settings.get("video.receiveCameras").getAsString());
        assertEquals("{}", settings.get("sounds.events").getAsString());
        assertFalse(settings.keySet().stream().anyMatch(key -> key.startsWith("video.camera") && key.endsWith("On")));
        assertEquals(400, save("video.cameraOn", "true"));
    }

    @Test
    void theCameraSettingsAreValidated() throws Exception {
        assertEquals(200, save("video.camera", "a1".repeat(32)));
        for (String quality : List.of("auto", "low", "medium", "high")) {
            assertEquals(200, save("video.cameraQuality", quality), quality);
        }
        assertEquals(200, save("video.receiveCameras", "false"));
        assertEquals("false", settings().get("video.receiveCameras").getAsString());
        assertEquals("high", settings().get("video.cameraQuality").getAsString());
        assertEquals(400, save("video.camera", "x".repeat(201)));
        assertEquals(400, save("video.camera", "duas\nlinhas"));
        assertEquals(400, save("video.cameraQuality", "4k"));
        assertEquals(400, save("video.cameraQuality", ""));
        assertEquals(400, save("video.receiveCameras", "sim"));
    }

    @Test
    void theSoundChoicesKeepTheShapeThePageReads() throws Exception {
        for (String valid : List.of("{}",
                "{\"message\":{\"src\":\"default\",\"volume\":100}}",
                "{\"dm\":{\"src\":\"off\",\"volume\":0},\"ring.incoming\":{\"volume\":55,\"src\":\"custom:3f2a9c1e-77aa\"}}",
                "{\"callMissed\":{\"src\":\"calls/call-ringback.mp3\",\"volume\":7}}",
                "{\"mic_off\":{\"src\":\"message-soft\",\"volume\":99}}",
                events(64))) {
            assertEquals(200, save("sounds.events", valid), valid);
            assertEquals(valid, settings().get("sounds.events").getAsString());
        }
        for (String invalid : List.of("", "[]", "null", "\"{}\"", "{", "{} {}", "{a:{\"src\":\"off\",\"volume\":1}}",
                "{'a':{'src':'off','volume':1}}", "{\"a\":{\"src\":\"off\",\"volume\":1},}", "{\"a\":\"default\"}",
                "{\"a\":{\"src\":\"off\"}}", "{\"a\":{\"volume\":10}}", "{\"a\":{\"src\":\"off\",\"volume\":101}}",
                "{\"a\":{\"src\":\"off\",\"volume\":-1}}", "{\"a\":{\"src\":\"off\",\"volume\":1.5}}",
                "{\"a\":{\"src\":\"off\",\"volume\":\"10\"}}", "{\"a\":{\"src\":\"off\",\"volume\":1e999999999}}",
                "{\"a\":{\"src\":\"off\",\"volume\":10,\"extra\":1}}", "{\"a\":{\"src\":7,\"volume\":10}}",
                "{\"a\":{\"src\":\"\",\"volume\":10}}", "{\"a\":{\"src\":\"../segredo\",\"volume\":10}}",
                "{\"a\":{\"src\":\"calls/../x\",\"volume\":10}}", "{\"a\":{\"src\":\"/etc/passwd\",\"volume\":10}}",
                "{\"a\":{\"src\":\"https://evil.example/x.mp3\",\"volume\":10}}", "{\"a\":{\"src\":\"custom:\",\"volume\":10}}",
                "{\"a\":{\"src\":\"custom:../x\",\"volume\":10}}", "{\"a b\":{\"src\":\"off\",\"volume\":10}}",
                "{\"a\":{\"src\":\"" + "x".repeat(81) + "\",\"volume\":10}}", "[".repeat(15_000),
                "{\"a\":" + "[".repeat(15_000) + "}", events(65), "{}" + " ".repeat(16_000))) {
            assertEquals(400, save("sounds.events", invalid), invalid.substring(0, Math.min(80, invalid.length())));
        }
        assertEquals(events(64), settings().get("sounds.events").getAsString());
    }

    @Test
    void whatTheSoundWheelStoredIsIgnored() throws Exception {
        for (Map.Entry<String, String> old : Map.of("soundboard.enabled", "false", "soundboard.0", "Pato", "soundboard.7", "Meu som").entrySet()) {
            Setting row = new Setting();
            row.setId(old.getKey());
            row.setValue(old.getValue());
            row.save();
        }
        Path slot = AppDirs.data().resolve("soundboard").resolve("slot-0");
        Files.createDirectories(slot.getParent());
        Files.writeString(slot, "arquivo da pessoa");

        HttpResponse<String> state = server.get("/api/state");
        assertEquals(200, state.statusCode());
        assertFalse(state.body().contains("soundboard"), state.body());
        assertEquals(200, save("video.receiveCameras", "false"));
        assertEquals(400, save("soundboard.enabled", "true"));
        assertEquals(400, save("soundboard.0", "Pato"));
        // Nothing the person had is removed.
        assertEquals("Meu som", Saveable.findById(Setting.class, "soundboard.7").getValue());
        assertTrue(Files.exists(slot));
    }

    @Test
    void theSoundWheelRoutesAreGone() throws Exception {
        assertEquals(404, server.get("/api/soundboard").statusCode());
        assertEquals(404, server.get("/api/soundboard/0").statusCode());
        HttpRequest put = server.request("/api/soundboard/0").PUT(HttpRequest.BodyPublishers.ofString("x")).build();
        assertEquals(404, TestServer.HTTP.send(put, HttpResponse.BodyHandlers.ofString()).statusCode());
        HttpRequest delete = server.request("/api/soundboard/0").DELETE().build();
        assertEquals(404, TestServer.HTTP.send(delete, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    private static String events(int count) {
        return IntStream.range(0, count).mapToObj(i -> "\"e" + i + "\":{\"src\":\"default\",\"volume\":50}")
                .collect(Collectors.joining(",", "{", "}"));
    }

    private static int save(String key, String value) throws IOException, InterruptedException {
        return server.putJson("/api/settings", GsonAPI.get().toJson(Map.of(key, value))).statusCode();
    }

    private static JsonObject settings() throws IOException, InterruptedException {
        return GsonAPI.get().fromJson(server.get("/api/state").body(), JsonObject.class).getAsJsonObject("settings");
    }
}
