package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.voice.entities.CustomSound;
import br.com.angatusistemas.voice.entities.Setting;
import br.com.angatusistemas.voice.utils.AppDirs;
import br.com.angatusistemas.voice.utils.AudioSamples;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The person's own notification sounds against the real server: the session gate, what is stored, every refusal, the
 * limit of files and what deleting one does to the choices.
 *
 * @author Angatu Sistemas
 */
class SoundRoutesTest {

    private static final Path FOLDER = AppDirs.data().resolve("sounds");
    private static TestServer server;

    @BeforeAll
    static void boot() throws Exception {
        server = TestServer.start();
    }

    // The test database and folder survive between runs.
    @BeforeEach
    void empty() throws IOException {
        Saveable.deleteAll(CustomSound.class);
        Saveable.deleteById(Setting.class, "sounds.events");
        for (Path file : stored()) {
            Files.delete(file);
        }
    }

    @Test
    void everyRouteRequiresASession() throws Exception {
        assertEquals(201, upload("keeper", AudioSamples.wav(1)).statusCode());
        List<HttpRequest> anonymous = List.of(
                HttpRequest.newBuilder(server.uri("/api/sounds")).build(),
                HttpRequest.newBuilder(server.uri("/api/sounds/keeper")).build(),
                HttpRequest.newBuilder(server.uri("/api/sounds/intruder")).header("X-Sound-Name", "x")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(AudioSamples.wav(1))).build(),
                HttpRequest.newBuilder(server.uri("/api/sounds/keeper")).DELETE().build(),
                HttpRequest.newBuilder(server.uri("/api/sounds/keeper")).header("Cookie", "av_session=forged").DELETE().build());
        for (HttpRequest request : anonymous) {
            assertEquals(401, TestServer.HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode(), request.toString());
        }
        assertEquals(1, listed().size());
    }

    @Test
    void anotherOriginCannotWrite() throws Exception {
        assertEquals(201, upload("keeper", AudioSamples.wav(1)).statusCode());
        HttpRequest put = server.request("/api/sounds/intruder").header("Origin", "http://evil.example").header("X-Sound-Name", "x")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(AudioSamples.wav(1))).build();
        HttpRequest delete = server.request("/api/sounds/keeper").header("Origin", "http://evil.example").DELETE().build();
        assertEquals(403, TestServer.HTTP.send(put, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(403, TestServer.HTTP.send(delete, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(1, listed().size());
    }

    @Test
    void storesListsServesAndReplaces() throws Exception {
        byte[] wav = AudioSamples.wav(2);
        HttpResponse<String> created = upload("3f2a9c1e-77aa-4b1f-9e61-0a1b2c3d4e5f", "Sino da sala (versão 2)", null, wav);
        assertEquals(201, created.statusCode(), created.body());
        JsonObject sound = json(created.body());
        assertEquals("Sino da sala (versão 2)", sound.get("name").getAsString());
        assertEquals("alert", sound.get("kind").getAsString());
        assertEquals("wav", sound.get("format").getAsString());
        assertEquals("audio/wav", sound.get("type").getAsString());
        assertEquals(wav.length, sound.get("size").getAsLong());
        assertEquals(2000, sound.get("durationMs").getAsLong());
        assertTrue(sound.get("createdAt").getAsLong() > 0);

        JsonObject listing = json(server.get("/api/sounds").body());
        assertEquals(sound, listing.getAsJsonArray("sounds").get(0));
        JsonObject limits = listing.getAsJsonObject("limits");
        assertEquals(30, limits.get("files").getAsInt());
        assertEquals(1_048_576, limits.getAsJsonObject("alert").get("bytes").getAsLong());
        assertEquals(10, limits.getAsJsonObject("alert").get("seconds").getAsInt());
        assertEquals(5_242_880, limits.getAsJsonObject("ring").get("bytes").getAsLong());
        assertEquals(60, limits.getAsJsonObject("ring").get("seconds").getAsInt());

        HttpResponse<byte[]> served = download("3f2a9c1e-77aa-4b1f-9e61-0a1b2c3d4e5f");
        assertEquals(200, served.statusCode());
        assertArrayEquals(wav, served.body());
        assertEquals("audio/wav", served.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("nosniff", served.headers().firstValue("X-Content-Type-Options").orElseThrow());

        byte[] mp3 = AudioSamples.mp3(40);
        HttpResponse<String> replaced = upload("3f2a9c1e-77aa-4b1f-9e61-0a1b2c3d4e5f", "Outro", null, mp3);
        assertEquals(200, replaced.statusCode(), replaced.body());
        assertEquals("audio/mpeg", download("3f2a9c1e-77aa-4b1f-9e61-0a1b2c3d4e5f").headers().firstValue("Content-Type").orElseThrow());
        assertArrayEquals(mp3, download("3f2a9c1e-77aa-4b1f-9e61-0a1b2c3d4e5f").body());
        assertEquals(1, listed().size());
        assertEquals(1, stored().size());
    }

    @Test
    void everyAcceptedFormatIsRecognised() throws Exception {
        assertEquals("flac", json(upload("a", AudioSamples.flac(44100)).body()).get("format").getAsString());
        assertEquals("ogg", json(upload("b", AudioSamples.vorbis(1)).body()).get("format").getAsString());
        assertEquals("m4a", json(upload("c", AudioSamples.m4a(1)).body()).get("format").getAsString());
        assertEquals("mp3", json(upload("d", AudioSamples.taggedMp3(10)).body()).get("format").getAsString());
        // A length the header does not tell is left to the page.
        JsonObject unknown = json(upload("e", AudioSamples.flac(0)).body());
        assertFalse(unknown.has("durationMs"));
        // "con" is a device name to Windows; the stored file carries a prefix.
        assertEquals(201, upload("con", AudioSamples.wav(1)).statusCode());
        assertEquals(200, download("con").statusCode());
    }

    @Test
    void anIdCannotLeaveTheFolder() throws Exception {
        for (String id : List.of("..%2F..%2Fdatabase", "..%5Cintruder", "%2E%2E", "Maiusculo", "com%20espaco", "-traco", "x".repeat(41), "a.b", "a_b")) {
            int status = upload(id, AudioSamples.wav(1)).statusCode();
            assertTrue(status == 400 || status == 404, id + " answered " + status);
            assertTrue(download(id).statusCode() >= 400, id);
            int removal = TestServer.HTTP.send(server.request("/api/sounds/" + id).DELETE().build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            assertTrue(removal >= 400 && removal < 500, id + " delete answered " + removal);
        }
        assertEquals(List.of(), stored());
        assertEquals(0, listed().size());
        assertFalse(Files.exists(AppDirs.data().resolve("intruder")));
    }

    @Test
    void refusesWhatIsNotAShortSound() throws Exception {
        byte[] wav = AudioSamples.wav(1);
        assertRefused(upload("a", "   ", null, wav), "nome");
        assertRefused(upload("a", "x".repeat(81), null, wav), "nome");
        assertRefused(upload("a", "linha\nquebrada", null, wav), "nome");
        assertRefused(upload("a", "ok", "música", wav), null);
        assertRefused(upload("a", "ok", "song", wav), "Tipo");
        assertRefused(upload("a", new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0}), "não é um áudio");
        assertRefused(upload("a", AudioSamples.video()), "não é um áudio");
        assertRefused(upload("a", new byte[0]), "Nenhum arquivo");
        assertRefused(upload("a", AudioSamples.wav(11)), "10 segundos");
        assertRefused(upload("a", "ok", "ring", AudioSamples.wav(61)), "60 segundos");
        HttpRequest noName = server.request("/api/sounds/a").PUT(HttpRequest.BodyPublishers.ofByteArray(wav)).build();
        assertRefused(TestServer.HTTP.send(noName, HttpResponse.BodyHandlers.ofString()), "nome");
        HttpRequest badEscape = server.request("/api/sounds/a").header("X-Sound-Name", "%zz")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(wav)).build();
        assertRefused(TestServer.HTTP.send(badEscape, HttpResponse.BodyHandlers.ofString()), "nome");
        HttpRequest chunked = server.request("/api/sounds/a").header("X-Sound-Name", "ok")
                .PUT(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(wav))).build();
        assertRefused(TestServer.HTTP.send(chunked, HttpResponse.BodyHandlers.ofString()), "Nenhum arquivo");
        assertEquals(List.of(), stored());
        assertEquals(0, listed().size());
    }

    @Test
    void theSizeLimitDependsOnTheKind() throws Exception {
        byte[] overAlert = padded(1_048_577);
        assertRefused(upload("a", overAlert), "1 MB");
        assertEquals(201, upload("a", padded(1_048_576)).statusCode());
        assertEquals(201, upload("b", "ok", "ring", overAlert).statusCode());
        assertEquals(201, upload("c", "ok", "ring", padded(5_242_880)).statusCode());
        assertRefused(upload("d", "ok", "ring", padded(5_242_881)), "5 MB");
        // The reason still arrives when much more than the limit was on its way.
        assertRefused(upload("d", "ok", "ring", padded(30 * 1_048_576)), "5 MB");
        assertEquals(5_242_880, download("c").body().length);
        // 11 seconds is too long for a notification and fine for a ringtone.
        assertEquals(201, upload("e", "ok", "ring", AudioSamples.wav(11)).statusCode());
        assertEquals(4, stored().size());
    }

    @Test
    void keepsAtMostThirtyEvenWhenTheyArriveTogether() throws Exception {
        byte[] wav = AudioSamples.wav(0.1);
        for (int i = 0; i < 25; i++) {
            assertEquals(201, upload("s" + i, wav).statusCode());
        }
        List<CompletableFuture<HttpResponse<String>>> together = new ArrayList<>();
        for (int i = 25; i < 37; i++) {
            together.add(TestServer.HTTP.sendAsync(put("s" + i, "ok", null, wav), HttpResponse.BodyHandlers.ofString()));
        }
        List<Integer> statuses = together.stream().map(future -> future.join().statusCode()).toList();
        assertEquals(5, statuses.stream().filter(status -> status == 201).count(), statuses.toString());
        assertEquals(7, statuses.stream().filter(status -> status == 400).count(), statuses.toString());
        assertEquals(30, listed().size());
        assertEquals(30, stored().size());
        assertRefused(upload("one-more", wav), "30 sons");
        assertEquals(200, upload("s0", wav).statusCode());
        assertEquals(200, delete("s1").statusCode());
        assertEquals(201, upload("one-more", wav).statusCode());
    }

    @Test
    void aFileRemovedByHandFreesItsPlaceAndDisappears() throws Exception {
        assertEquals(201, upload("gone", AudioSamples.wav(1)).statusCode());
        Files.delete(FOLDER.resolve("sound-gone"));
        assertEquals(0, listed().size());
        assertEquals(404, download("gone").statusCode());
        assertEquals(201, upload("gone", AudioSamples.wav(1)).statusCode());
        assertEquals(1, listed().size());
    }

    @Test
    void deletingSendsEveryEventThatUsedItBackToTheDefault() throws Exception {
        upload("bell", AudioSamples.wav(1));
        upload("horn", AudioSamples.wav(1));
        String events = "{\"message\":{\"src\":\"custom:bell\",\"volume\":40},\"mention\":{\"src\":\"custom:horn\",\"volume\":100},"
                + "\"join\":{\"src\":\"custom:bell\",\"volume\":0},\"error\":{\"src\":\"off\",\"volume\":70}}";
        assertEquals(200, server.putJson("/api/settings", GsonAPI.get().toJson(Map.of("sounds.events", events))).statusCode());

        HttpResponse<String> deleted = delete("bell");
        assertEquals(200, deleted.statusCode(), deleted.body());
        JsonObject left = json(json(deleted.body()).get("events").getAsString());
        assertEquals(json("{\"src\":\"default\",\"volume\":40}"), left.get("message"));
        assertEquals(json("{\"src\":\"default\",\"volume\":0}"), left.get("join"));
        assertEquals(json("{\"src\":\"custom:horn\",\"volume\":100}"), left.get("mention"));
        assertEquals(json("{\"src\":\"off\",\"volume\":70}"), left.get("error"));
        JsonObject state = json(server.get("/api/state").body()).getAsJsonObject("settings");
        assertEquals(json(deleted.body()).get("events"), state.get("sounds.events"));

        assertEquals(404, download("bell").statusCode());
        assertEquals(404, delete("bell").statusCode());
        assertEquals(1, listed().size());
        assertEquals(List.of(FOLDER.resolve("sound-horn")), stored());
    }

    @Test
    void deletingWithNoChoiceStoredAnswersTheDefault() throws Exception {
        upload("bell", AudioSamples.wav(1));
        assertEquals("{}", json(delete("bell").body()).get("events").getAsString());
    }

    /* A valid one-second file followed by silence nobody counts: only its size changes. */
    private static byte[] padded(int length) {
        return Arrays.copyOf(AudioSamples.wav(1), length);
    }

    private static void assertRefused(HttpResponse<String> response, String text) {
        assertEquals(400, response.statusCode(), response.body());
        if (text != null) {
            assertTrue(response.body().contains(text), response.body());
        }
    }

    private static HttpRequest put(String id, String name, String kind, byte[] data) {
        HttpRequest.Builder request = server.request("/api/sounds/" + id)
                .header("Content-Type", "application/octet-stream")
                .header("X-Sound-Name", URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"))
                .PUT(HttpRequest.BodyPublishers.ofByteArray(data));
        if (kind != null) {
            request.header("X-Sound-Kind", URLEncoder.encode(kind, StandardCharsets.UTF_8));
        }
        return request.build();
    }

    private static HttpResponse<String> upload(String id, String name, String kind, byte[] data) throws IOException, InterruptedException {
        return TestServer.HTTP.send(put(id, name, kind, data), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> upload(String id, byte[] data) throws IOException, InterruptedException {
        return upload(id, "Som de teste", null, data);
    }

    private static HttpResponse<byte[]> download(String id) throws IOException, InterruptedException {
        return TestServer.HTTP.send(server.request("/api/sounds/" + id).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpResponse<String> delete(String id) throws IOException, InterruptedException {
        return TestServer.HTTP.send(server.request("/api/sounds/" + id).DELETE().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonArray listed() throws IOException, InterruptedException {
        return json(server.get("/api/sounds").body()).getAsJsonArray("sounds");
    }

    private static JsonObject json(String text) {
        return GsonAPI.get().fromJson(text, JsonObject.class);
    }

    private static List<Path> stored() throws IOException {
        if (!Files.isDirectory(FOLDER)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(FOLDER)) {
            return files.sorted().toList();
        }
    }
}
