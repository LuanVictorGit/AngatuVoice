package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.services.CallService;
import com.google.gson.JsonObject;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The app against a server from before spaces: it is recognised by its welcome, the new requests are refused at once
 * instead of waiting for an answer that never comes, and chat and calls work as before.
 *
 * @author Angatu Sistemas
 */
class OlderServerTest {

    private static final String ANA = "aaaaaaaaaaaaaaaaaaaa";

    private static FakeRelay relay;
    private static Page page;

    @BeforeAll
    static void boot() throws Exception {
        relay = new FakeRelay();
        relay.greet(app -> List.of(Page.json("{\"t\":\"welcome\",\"proto\":2,\"http\":\"" + FakeRelay.HTTP_TOKEN
                + "\",\"admin\":{\"admin\":false,\"active\":false},\"mutedUntil\":0,\"peers\":[{\"id\":\"" + ANA
                + "\",\"pub\":\"x\",\"name\":\"Ana\",\"groups\":[\"publico\"]}]}")));
        relay.answer(request -> switch (request.get("t").getAsString()) {
            case "chat.unread" -> Page.json("{\"chats\":{\"publico\":{\"count\":2,\"mentions\":0,\"lastSeq\":7,\"readSeq\":5}}}");
            // An older server answers unknown chat and admin requests, and says nothing about all the others.
            default -> null;
        });
        page = Page.open(TestServer.start(relay.address()));
        page.stateWhen("connected", state -> state.getAsJsonObject("net").get("connected").getAsBoolean()
                && state.getAsJsonObject("unread").has("publico"));
    }

    @Test
    void theStateHasNothingTheServerCannotDo() throws Exception {
        JsonObject state = page.state();
        assertFalse(state.has("spaces"));
        assertFalse(state.has("profile"));
        assertFalse(state.has("server"));
        JsonObject ana = state.getAsJsonArray("peers").asList().stream().map(e -> e.getAsJsonObject())
                .filter(peer -> ANA.equals(peer.get("id").getAsString())).findFirst().orElseThrow();
        assertTrue(ana.get("online").getAsBoolean());
        for (String field : new String[] {"status", "statusText", "accent", "avatarMedia", "bannerMedia"}) {
            assertEquals("", ana.get(field).getAsString(), field);
        }
        assertTrue(ana.getAsJsonArray("spaces").isEmpty());
        assertEquals(2, state.getAsJsonObject("unread").getAsJsonObject("publico").get("count").getAsInt());
    }

    @Test
    void newRequestsAreRefusedAtOnceAndNeverSent() throws Exception {
        long started = System.nanoTime();
        for (String type : new String[] {"space.list", "profile.get", "chat.search", "report.create", "admin.overview"}) {
            HttpResponse<String> response = page.app().postJson("/api/net/" + type, "{}");
            assertEquals(400, response.statusCode(), type);
            assertEquals("Este pedido não existe.", response.body());
            assertFalse(relay.heard(frame -> type.equals(frame.get("t").getAsString())), type);
        }
        HttpResponse<String> upload = TestServer.HTTP.send(page.app().request("/api/media").header("X-Media-Kind", "avatar")
                .POST(HttpRequest.BodyPublishers.ofString("GIF89a")).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(400, upload.statusCode());
        assertTrue(relay.uploads().isEmpty());
        assertEquals(404, page.app().get("/api/media/" + "0".repeat(32)).statusCode());
        assertEquals(404, page.app().get("/api/messages?chat=c_0000000000000001").statusCode());
        assertTrue(System.nanoTime() - started < 5_000_000_000L, "nothing may wait for the old server");
    }

    @Test
    void directCallsRingAndConnectAsBefore() throws Exception {
        String room = CallService.dmRoom(relay.appId(), ANA);
        relay.send("{\"t\":\"route\",\"from\":\"" + ANA + "\",\"f\":{\"t\":\"call\",\"room\":\"" + room
                + "\",\"joined\":true,\"ring\":true}}");
        JsonObject ringing = page.await("call.incoming", data -> !data.getAsJsonArray("calls").isEmpty());
        assertEquals(room, ringing.getAsJsonArray("calls").get(0).getAsJsonObject().get("room").getAsString());
        assertEquals(204, page.app().postJson("/api/call/state", "{\"room\":\"" + room + "\",\"joined\":true}").statusCode());
        JsonObject sent = relay.await("its own call", frame -> "route".equals(frame.get("t").getAsString())
                && "call".equals(frame.getAsJsonObject("f").get("t").getAsString()));
        assertEquals(ANA, sent.get("to").getAsString());
        assertFalse(page.saw("call.removed"));
        assertEquals(204, page.app().postJson("/api/call/state", "{\"room\":\"" + room + "\",\"joined\":false}").statusCode());
    }

    @Test
    void theOldProfilePictureStillGoesToEveryone() throws Exception {
        HttpResponse<String> response = page.app().putJson("/api/me/avatar", "{\"data\":\"\"}");
        assertEquals(204, response.statusCode());
        JsonObject sent = relay.await("the profile", frame -> "route".equals(frame.get("t").getAsString())
                && "profile".equals(frame.getAsJsonObject("f").get("t").getAsString()));
        assertEquals("*", sent.get("to").getAsString());
    }
}
