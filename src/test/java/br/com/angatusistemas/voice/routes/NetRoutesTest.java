package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The bridge routes against the real server with no connection to the network server: the session gate, the closed list
 * of requests, what is refused before anything is sent, and the new settings.
 *
 * @author Angatu Sistemas
 */
class NetRoutesTest {

    private static final String CHANNEL = "c_0000000000000001";

    private static TestServer server;

    @BeforeAll
    static void boot() throws Exception {
        server = TestServer.start();
    }

    @Test
    void everyNewRouteRequiresASession() throws Exception {
        assertEquals(401, anonymous("/api/net/space.list", "POST", "{}"));
        assertEquals(401, anonymous("/api/media", "POST", "GIF89a"));
        assertEquals(401, anonymous("/api/media/" + "0".repeat(32), "GET", ""));
    }

    @Test
    void anotherOriginMayNotWrite() throws Exception {
        for (String path : new String[] {"/api/net/space.list", "/api/media"}) {
            HttpRequest request = server.request(path).header("Origin", "https://evil.example")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
            assertEquals(403, TestServer.HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void onlyListedRequestsExist() throws Exception {
        for (String type : new String[] {"admin.wipe", "admin.ban", "chat.send", "hello", "route", "space.", "SPACE.LIST"}) {
            assertEquals(404, server.postJson("/api/net/" + type, "{}").statusCode(), type);
        }
    }

    @Test
    void aFieldOfTheWrongShapeIsRefusedBeforeAnythingIsSent() throws Exception {
        refused("space.join", "{\"invite\":42}");
        refused("space.update", "{\"space\":\"s_x\"}");
        refused("space.update", "{\"defaultPermissions\":1.5}");
        refused("space.update", "{\"defaultPermissions\":1e999999999}");
        refused("channel.create", "{\"readOnly\":\"true\"}");
        refused("channel.reorder", "{\"channels\":[\"c_0000000000000001\",{}]}");
        refused("profile.set", "{\"avatar\":\"../../etc\"}");
        refused("space.create", "{\"name\":\"" + "a".repeat(161) + "\"}");
        refused("chat.search", "{\"q\":\"oi\",\"chat\":\"dm:a+b\"}");
        refused("space.create", "[1]");
        refused("space.create", "{\"name\":");
        refused("space.create", "{\"ignored\":\"" + "a".repeat(70_000) + "\"}");
    }

    @Test
    void withoutAConnectionAGoodRequestSaysSo() throws Exception {
        assertEquals(503, server.postJson("/api/net/space.list", "").statusCode());
        assertEquals(503, server.postJson("/api/net/space.create", "{\"name\":\"Turma\"}").statusCode());
    }

    // The library screens incoming requests: what people ordinarily write about themselves must not be taken for an attack.
    @Test
    void ordinaryTextStillReachesTheBridge() throws Exception {
        String ordinary = "Eu <3 música & jogos: \\\"bora\\\"? (às 20h) — selecione um canal; #geral @Ana 100% / C:\\\\pasta";
        for (String[] request : new String[][] {{"profile.set", "bio"}, {"chat.search", "q"}, {"admin.settings.set", "motd"}}) {
            HttpResponse<String> response = server.postJson("/api/net/" + request[0], "{\"" + request[1] + "\":\"" + ordinary + "\"}");
            assertEquals(503, response.statusCode(), request[0] + ": " + response.body());
        }
    }

    @Test
    void picturesAreBoundedBeforeTheyAreSent() throws Exception {
        assertEquals(400, upload("avatar", new byte[0]).statusCode());
        assertEquals(400, upload("video", new byte[10]).statusCode());
        HttpResponse<String> large = upload("avatar", new byte[1024 * 1024 + 1]);
        assertEquals(413, large.statusCode());
        assertEquals("A imagem passa de 1 MB.", large.body());
        assertEquals(413, upload("banner", new byte[3 * 1024 * 1024 + 1]).statusCode());
        assertEquals(503, upload("banner", new byte[2 * 1024 * 1024]).statusCode());
        assertEquals(404, server.get("/api/media/nada").statusCode());
        assertEquals(503, server.get("/api/media/" + "0".repeat(32)).statusCode());
    }

    @Test
    void aChannelNobodyKnowsIsNeitherAChatNorACall() throws Exception {
        assertEquals(404, server.get("/api/messages?chat=" + CHANNEL).statusCode());
        assertEquals(400, server.postJson("/api/messages/typing", "{\"chat\":\"" + CHANNEL + "\"}").statusCode());
        HttpResponse<String> join = server.postJson("/api/call/state", "{\"room\":\"" + CHANNEL + "\",\"joined\":true}");
        assertEquals(400, join.statusCode());
        assertTrue(join.body().contains("Canal de voz"), join.body());
        // Leaving is accepted even after the channel is gone.
        assertEquals(204, server.postJson("/api/call/state", "{\"room\":\"" + CHANNEL + "\",\"joined\":false}").statusCode());
    }

    @Test
    void theStateKeepsItsShapeBeforeAnyServerAnswered() throws Exception {
        JsonObject state = Page.json(server.get("/api/state").body());
        assertFalse(state.has("spaces"));
        assertFalse(state.has("profile"));
        assertFalse(state.has("server"));
        assertTrue(state.getAsJsonObject("recent").isEmpty());
        assertEquals("{}", state.getAsJsonObject("settings").get("notify.chats").getAsString());
        assertEquals("true", state.getAsJsonObject("settings").get("notify.sounds").getAsString());
    }

    @Test
    void notificationChoicesAreValidated() throws Exception {
        String good = "{\\\"publico\\\":\\\"none\\\",\\\"" + CHANNEL + "\\\":\\\"all\\\",\\\"s_0000000000000001\\\":\\\"mentions\\\","
                + "\\\"dm:0123456789abcdef0123\\\":\\\"none\\\",\\\"g_0000000000000001\\\":\\\"all\\\"}";
        assertEquals(200, server.putJson("/api/settings", "{\"notify.chats\":\"" + good + "\"}").statusCode());
        for (String bad : new String[] {"[]", "{\\\"publico\\\":\\\"loud\\\"}", "{\\\"qualquer\\\":\\\"all\\\"}",
                "{\\\"publico\\\":1}", "{publico:\\\"all\\\"}", "{} {}"}) {
            assertEquals(400, server.putJson("/api/settings", "{\"notify.chats\":\"" + bad + "\"}").statusCode(), bad);
        }
        assertEquals(200, server.putJson("/api/settings", "{\"notify.sounds\":\"false\"}").statusCode());
        assertEquals(400, server.putJson("/api/settings", "{\"notify.sounds\":\"talvez\"}").statusCode());
        assertEquals(200, server.putJson("/api/settings", "{\"notify.chats\":\"{}\",\"notify.sounds\":\"true\"}").statusCode());
    }

    private static void refused(String type, String body) throws Exception {
        HttpResponse<String> response = server.postJson("/api/net/" + type, body);
        assertEquals(400, response.statusCode(), type + " " + body.substring(0, Math.min(body.length(), 80)));
    }

    private static HttpResponse<String> upload(String kind, byte[] data) throws Exception {
        return TestServer.HTTP.send(server.request("/api/media").header("X-Media-Kind", kind)
                .POST(HttpRequest.BodyPublishers.ofByteArray(data)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int anonymous(String path, String method, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(server.uri(path))
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        return TestServer.HTTP.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
