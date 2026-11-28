package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.gson.GsonAPI;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The call and settings routes against the real server: the session gate, the decline route, and the state and settings
 * contract the interface depends on.
 *
 * @author Angatu Sistemas
 */
class CallRoutesTest {

    private static TestServer server;

    @BeforeAll
    static void boot() throws Exception {
        server = TestServer.start();
    }

    @Test
    void decliningRequiresASession() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(server.uri("/api/call/decline"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"room\":\"publico\"}")).build();
        assertEquals(401, TestServer.HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void decliningAnInventedRoomIsRefused() throws Exception {
        assertEquals(400, post("/api/call/decline", "{\"room\":\"dm:nada\"}").statusCode());
        assertEquals(400, post("/api/call/decline", "{}").statusCode());
    }

    @Test
    void decliningARoomThatIsNotRingingChangesNothing() throws Exception {
        assertEquals(204, post("/api/call/decline", "{\"room\":\"publico\"}").statusCode());
    }

    @Test
    void theStateCarriesWhatTheCallScreenRenders() throws Exception {
        JsonObject state = GsonAPI.get().fromJson(get("/api/state").body(), JsonObject.class);
        assertTrue(state.get("incoming").isJsonArray());
        assertTrue(state.get("monitors").isJsonArray());
        assertTrue(state.get("peers").isJsonArray());
    }

    @Test
    void minimizingStaysOnTheTaskbarAndTheWindowOpensByDefault() throws Exception {
        JsonObject settings = GsonAPI.get().fromJson(get("/api/state").body(), JsonObject.class).getAsJsonObject("settings");
        assertEquals("false", settings.get("minimizeToTray").getAsString());
        assertEquals("true", settings.get("closeToTray").getAsString());
        assertEquals("false", settings.get("startMinimized").getAsString());
        assertEquals("true", settings.get("sounds.ring").getAsString());
    }

    @Test
    void theNewVideoAndMuteSettingsAreValidated() throws Exception {
        assertEquals(200, put("/api/settings", "{\"video.resolution\":\"native\"}").statusCode());
        assertEquals(200, put("/api/settings", "{\"video.priority\":\"motion\"}").statusCode());
        assertEquals(200, put("/api/settings", "{\"audio.peerMutes\":\"[\\\"abc\\\"]\"}").statusCode());
        assertEquals(400, put("/api/settings", "{\"video.resolution\":\"9000\"}").statusCode());
        assertEquals(400, put("/api/settings", "{\"video.priority\":\"tudo\"}").statusCode());
        assertEquals(400, put("/api/settings", "{\"audio.peerMutes\":\"nada\"}").statusCode());
    }

    private static HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return server.get(path);
    }

    private static HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        return TestServer.HTTP.send(server.request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> put(String path, String body) throws IOException, InterruptedException {
        return server.putJson(path, body);
    }
}
