package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.services.Notifications;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * The app against a server that has spaces, played frame by frame: what the state and the live channel carry, which
 * voice channels may be joined, who is taken out of them, what is announced and what the bridge sends and returns.
 *
 * @author Angatu Sistemas
 */
@TestMethodOrder(OrderAnnotation.class)
class ModernServerTest {

    private static final String ANA = "aaaaaaaaaaaaaaaaaaaa";
    private static final String BIA = "bbbbbbbbbbbbbbbbbbbb";
    private static final String CAIO = "cccccccccccccccccccc";
    private static final String SPACE = "s_0000000000000001";
    private static final String TEXT = "c_0000000000000001";
    private static final String VOICE = "c_0000000000000002";
    private static final String MEDIA = "0".repeat(32);

    private static final BlockingQueue<String[]> BALLOONS = new LinkedBlockingQueue<>();
    private static final BlockingQueue<Integer> CARDS = new LinkedBlockingQueue<>();

    private static FakeRelay relay;
    private static Page page;
    private static volatile String members = "[]";

    @BeforeAll
    static void boot() throws Exception {
        Notifications.bind((title, body) -> BALLOONS.add(new String[] {title, body}), () -> false);
        Notifications.bindRinging(calls -> CARDS.add(calls.size()));
        relay = new FakeRelay();
        relay.greet(app -> List.of(
                // Before the welcome: Bia arrives after the list was made, and Caio leaves.
                frame("{\"t\":\"online\",\"peer\":" + peer(BIA, "Bia", "online", "[]") + "}"),
                frame("{\"t\":\"offline\",\"id\":\"" + CAIO + "\"}"),
                frame("{\"t\":\"welcome\",\"proto\":2,\"http\":\"" + FakeRelay.HTTP_TOKEN
                        + "\",\"admin\":{\"admin\":true,\"active\":true},\"mutedUntil\":0,\"peers\":["
                        + peer(ANA, "Ana", "idle", "[\"" + SPACE + "\"]") + "," + peer(CAIO, "Caio", "online", "[]")
                        + "],\"spaces\":[" + view(app, 1023, 896) + "],\"profile\":" + profile(app, "online")
                        + ",\"server\":{\"motd\":\"oi\",\"spaceCreation\":\"anyone\",\"maxUploadBytes\":1000}}")));
        relay.answer(request -> switch (request.get("t").getAsString()) {
            case "chat.unread" -> frame("{\"chats\":{\"" + TEXT + "\":{\"count\":1,\"mentions\":0,\"lastSeq\":3,\"readSeq\":2,"
                    + "\"last\":{\"from\":\"" + ANA + "\",\"name\":\"Ana\",\"text\":\"bom dia\",\"ts\":10,\"attachments\":0}},"
                    + "\"" + direct(relay.appId(), CAIO) + "\":{\"count\":0,\"mentions\":0,\"lastSeq\":2,\"readSeq\":2,"
                    + "\"last\":{\"from\":\"" + CAIO + "\",\"name\":\"Caio\",\"text\":\"até\",\"ts\":9,\"attachments\":1}}}}");
            case "space.members" -> frame("{\"members\":" + members + "}");
            case "chat.search" -> frame("{\"messages\":[" + message(1, direct(relay.appId(), ANA), relay.appId(), "oi", "[]") + ","
                    + message(2, TEXT, ANA, "oi", "[]") + "],\"next\":0}");
            case "admin.reports" -> frame("{\"reports\":[{\"id\":\"r1\",\"person\":\"" + ANA + "\",\"chat\":\""
                    + direct(relay.appId(), ANA) + "\"},{\"id\":\"r2\",\"person\":\"" + ANA + "\",\"chat\":\"" + direct(ANA, BIA)
                    + "\"},{\"id\":\"r3\",\"person\":\"" + ANA + "\"}],\"next\":0}");
            case "space.join" -> frame("{\"ok\":false,\"error\":\"Convite inválido ou expirado.\"}");
            default -> new JsonObject();
        });
        page = Page.open(TestServer.start(relay.address()));
        page.stateWhen("connected", state -> state.getAsJsonObject("net").get("connected").getAsBoolean()
                && state.getAsJsonObject("recent").size() == 2);
    }

    @Test
    @Order(1)
    void theStateCarriesSpacesProfilesAndTheLastMessages() throws Exception {
        JsonObject state = page.state();
        assertEquals(SPACE, state.getAsJsonArray("spaces").get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("online", state.getAsJsonObject("profile").get("status").getAsString());
        assertEquals("oi", state.getAsJsonObject("server").get("motd").getAsString());
        JsonObject ana = peerIn(state, ANA);
        assertEquals("idle", ana.get("status").getAsString());
        assertEquals("jogando", ana.get("statusText").getAsString());
        assertEquals("#aa00ff", ana.get("accent").getAsString());
        assertEquals(MEDIA, ana.get("avatarMedia").getAsString());
        assertEquals(SPACE, ana.getAsJsonArray("spaces").get(0).getAsString());
        // What came before the welcome is not undone by its list.
        assertTrue(peerIn(state, BIA).get("online").getAsBoolean());
        assertFalse(state.getAsJsonArray("peers").asList().stream()
                .anyMatch(p -> CAIO.equals(p.getAsJsonObject().get("id").getAsString())
                        && p.getAsJsonObject().get("online").getAsBoolean()));
        JsonObject recent = state.getAsJsonObject("recent");
        assertEquals("bom dia", recent.getAsJsonObject(TEXT).get("text").getAsString());
        assertEquals(1, recent.getAsJsonObject("dm:" + CAIO).get("attachments").getAsInt());
        // Someone only ever heard from in a direct conversation is listed too.
        JsonObject listed = page.stateWhen("Caio listed", s -> s.getAsJsonArray("peers").asList().stream()
                .anyMatch(p -> CAIO.equals(p.getAsJsonObject().get("id").getAsString())));
        assertEquals("", peerIn(listed, CAIO).get("status").getAsString());
    }

    @Test
    @Order(2)
    void aChannelMessageIsAnnouncedByItsChannelAndSpace() throws Exception {
        BALLOONS.clear();
        String mention = "<@" + relay.appId() + "> olha <@" + ANA + ">";
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(5, TEXT, ANA, mention, "[\"" + relay.appId() + "\"]") + "}");
        JsonObject view = page.await("chat.new", data -> true);
        assertEquals(TEXT, view.get("chat").getAsString());
        assertFalse(view.get("mine").getAsBoolean());
        String[] balloon = BALLOONS.poll(10, TimeUnit.SECONDS);
        assertEquals("#geral (Turma)", balloon[0]);
        assertTrue(balloon[1].startsWith("Ana mencionou você: @"), balloon[1]);
        assertTrue(balloon[1].endsWith("olha @Ana"), balloon[1]);
        JsonObject state = page.state();
        assertEquals(2, state.getAsJsonObject("unread").getAsJsonObject(TEXT).get("count").getAsInt());
        assertEquals(mention, state.getAsJsonObject("recent").getAsJsonObject(TEXT).get("text").getAsString());
        // The channel is a conversation of this person: the page is asked to the server (the fake answers nothing useful).
        assertEquals(204, page.app().postJson("/api/messages/typing", "{\"chat\":\"" + TEXT + "\"}").statusCode());
        relay.await("typing in the channel", frame -> "chat.typing".equals(frame.get("t").getAsString()));
    }

    @Test
    @Order(3)
    void eachConversationAndDoNotDisturbChooseWhatIsAnnounced() throws Exception {
        choose("{\\\"" + SPACE + "\\\":\\\"mentions\\\"}");
        BALLOONS.clear();
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(6, TEXT, ANA, "sem menção", "[]") + "}");
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(7, "publico", ANA, "no geral", "[]") + "}");
        assertEquals("no geral", BALLOONS.poll(10, TimeUnit.SECONDS)[1]);
        // The channel's own choice wins over its space's.
        choose("{\\\"" + SPACE + "\\\":\\\"all\\\",\\\"" + TEXT + "\\\":\\\"none\\\"}");
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(8, TEXT, ANA, "mudo", "[\"" + relay.appId() + "\"]") + "}");
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(9, "dm:" + direct(relay.appId(), ANA).substring(3), ANA, "direta", "[]") + "}");
        assertEquals("direta", BALLOONS.poll(10, TimeUnit.SECONDS)[1]);
        choose("{}");
        relay.send("{\"t\":\"profile.update\",\"profile\":" + profile(relay.appId(), "dnd") + "}");
        page.await("profile.update", data -> "dnd".equals(data.get("status").getAsString()));
        BALLOONS.clear();
        CARDS.clear();
        String room = direct(relay.appId(), ANA);
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(10, room, ANA, "silêncio", "[\"" + relay.appId() + "\"]") + "}");
        relay.send("{\"t\":\"route\",\"from\":\"" + ANA + "\",\"f\":{\"t\":\"call\",\"room\":\"" + room + "\",\"joined\":true,\"ring\":true}}");
        // The interface still learns of the call; nothing is shown outside the window.
        page.await("call.incoming", data -> !data.getAsJsonArray("calls").isEmpty());
        assertEquals(0, CARDS.poll(10, TimeUnit.SECONDS));
        relay.send("{\"t\":\"route\",\"from\":\"" + ANA + "\",\"f\":{\"t\":\"call\",\"room\":\"" + room + "\",\"joined\":false}}");
        page.await("call.missed", data -> true);
        assertTrue(BALLOONS.poll(500, TimeUnit.MILLISECONDS) == null);
        relay.send("{\"t\":\"profile.update\",\"profile\":" + profile(relay.appId(), "online") + "}");
        page.await("profile.update", data -> "online".equals(data.get("status").getAsString()));
    }

    @Test
    @Order(4)
    void aVoiceChannelNeverRingsAndOnlyItsMembersAreInIt() throws Exception {
        page.forgetEvents();
        assertEquals(400, call(TEXT, true).statusCode());
        assertEquals(204, call(VOICE, true).statusCode());
        JsonObject sent = relay.await("the channel call", frame -> "route".equals(frame.get("t").getAsString())
                && VOICE.equals(frame.get("to").getAsString()) && "call".equals(frame.getAsJsonObject("f").get("t").getAsString()));
        assertFalse(sent.getAsJsonObject("f").get("ring").getAsBoolean());
        // Bia does not share the space: what she says about the channel counts for nothing.
        relay.send(joins(BIA));
        relay.send(joins(ANA));
        page.await("call.state", data -> data.getAsJsonArray("members").asList().stream().anyMatch(m -> m.getAsString().equals(ANA)));
        JsonObject state = page.state();
        List<String> inside = state.getAsJsonObject("calls").getAsJsonArray(VOICE).asList().stream().map(JsonElement::getAsString)
                .sorted().toList();
        assertEquals(List.of(relay.appId(), ANA).stream().sorted().toList(), inside);
        assertTrue(state.getAsJsonArray("incoming").isEmpty());
        assertFalse(page.saw("call.missed"));
    }

    @Test
    @Order(5)
    void whoeverMayNoLongerConnectIsTakenOutOfTheCall() throws Exception {
        // The permission left the default: Ana, without a role, may not connect any more. This person owns the space.
        members = "[{\"id\":\"" + relay.appId() + "\",\"roles\":[]},{\"id\":\"" + ANA + "\",\"roles\":[]}]";
        relay.send("{\"t\":\"space.update\",\"space\":" + view(relay.appId(), 1023, 128) + "}");
        page.await("space.update", data -> data.get("defaultPermissions").getAsInt() == 128);
        relay.await("the member question", frame -> "space.members".equals(frame.get("t").getAsString()));
        page.await("call.state", data -> VOICE.equals(data.get("room").getAsString())
                && data.getAsJsonArray("members").asList().stream().noneMatch(m -> m.getAsString().equals(ANA)));
        assertEquals(2, page.state().getAsJsonArray("spaces").get(0).getAsJsonObject().get("memberCount").getAsInt());
        assertFalse(page.saw("call.removed"));
    }

    @Test
    @Order(6)
    void losingTheChannelOrGoingInvisibleTakesThisPersonOut() throws Exception {
        relay.send("{\"t\":\"space.update\",\"space\":" + view(relay.appId(), 128, 128) + "}");
        JsonObject removed = page.await("call.removed", data -> true);
        assertEquals(VOICE, removed.get("room").getAsString());
        assertEquals("access", removed.get("reason").getAsString());
        relay.await("leaving", frame -> "route".equals(frame.get("t").getAsString()) && VOICE.equals(frame.get("to").getAsString())
                && !frame.getAsJsonObject("f").get("joined").getAsBoolean());
        HttpResponse<String> denied = call(VOICE, true);
        assertEquals(400, denied.statusCode());
        assertTrue(denied.body().contains("permissão"), denied.body());

        relay.send("{\"t\":\"space.update\",\"space\":" + view(relay.appId(), 1023, 896) + "}");
        page.await("space.update", data -> data.get("defaultPermissions").getAsInt() == 896);
        assertEquals(204, call(VOICE, true).statusCode());
        relay.send("{\"t\":\"profile.update\",\"profile\":" + profile(relay.appId(), "invisible") + "}");
        assertEquals("invisible", page.await("call.removed", data -> true).get("reason").getAsString());
        HttpResponse<String> hidden = call(VOICE, true);
        assertEquals(400, hidden.statusCode());
        assertTrue(hidden.body().contains("invisível"), hidden.body());
        assertEquals(400, call("publico", true).statusCode());
        relay.send("{\"t\":\"profile.update\",\"profile\":" + profile(relay.appId(), "online") + "}");
        page.await("profile.update", data -> "online".equals(data.get("status").getAsString()));
    }

    @Test
    @Order(7)
    void theBridgeSendsOnlyKnownFieldsAndNamesConversationsAsTheInterfaceDoes() throws Exception {
        HttpResponse<String> search = page.app().postJson("/api/net/chat.search",
                "{\"q\":\"oi\",\"chat\":\"dm:" + ANA + "\",\"t\":\"admin.wipe\",\"r\":\"9\",\"password\":\"x\",\"limit\":5,\"from\":\"\"}");
        assertEquals(200, search.statusCode(), search.body());
        JsonObject sent = relay.await("the search", frame -> "chat.search".equals(frame.get("t").getAsString()));
        assertEquals(java.util.Set.of("t", "r", "q", "chat", "limit"), sent.keySet());
        JsonObject answer = Page.json(search.body());
        assertFalse(answer.has("ok") || answer.has("t") || answer.has("r"));
        JsonObject first = answer.getAsJsonArray("messages").get(0).getAsJsonObject();
        assertEquals("dm:" + ANA, first.get("chat").getAsString());
        assertTrue(first.get("mine").getAsBoolean());
        assertEquals(TEXT, answer.getAsJsonArray("messages").get(1).getAsJsonObject().get("chat").getAsString());

        JsonObject reports = Page.json(page.app().postJson("/api/net/admin.reports", "{}").body());
        assertEquals("dm:" + ANA, reports.getAsJsonArray("reports").get(0).getAsJsonObject().get("chat").getAsString());
        assertEquals(direct(ANA, BIA), reports.getAsJsonArray("reports").get(1).getAsJsonObject().get("chat").getAsString());
        assertFalse(reports.getAsJsonArray("reports").get(2).getAsJsonObject().has("mine"));
        relay.send("{\"t\":\"admin.report\",\"openReports\":3,\"report\":{\"id\":\"r4\",\"person\":\"" + relay.appId()
                + "\",\"chat\":\"" + direct(relay.appId(), ANA) + "\"}}");
        JsonObject report = page.await("admin.report", data -> true);
        assertEquals(3, report.get("openReports").getAsInt());
        assertEquals("dm:" + ANA, report.getAsJsonObject("report").get("chat").getAsString());
        assertTrue(report.getAsJsonObject("report").get("mine").getAsBoolean());

        HttpResponse<String> refused = page.app().postJson("/api/net/space.join", "{\"invite\":\"abc\"}");
        assertEquals(400, refused.statusCode());
        assertEquals("Convite inválido ou expirado.", refused.body());
        assertEquals("{}", page.app().postJson("/api/net/space.leave", "{\"space\":\"" + SPACE + "\"}").body());
    }

    @Test
    @Order(8)
    void picturesGoThroughWithTheTokenAndTheServersRefusals() throws Exception {
        HttpResponse<String> stored = upload("icon", "GIF89a");
        assertEquals(201, stored.statusCode(), stored.body());
        assertEquals(MEDIA, Page.json(stored.body()).get("id").getAsString());
        assertEquals(FakeRelay.HTTP_TOKEN + " icon 6", relay.uploads().getLast());
        HttpResponse<String> refused = upload("avatar", "PNG...");
        assertEquals(415, refused.statusCode());
        assertEquals("Use uma imagem WebP ou GIF válida.", refused.body());
        HttpResponse<String> picture = page.app().get("/api/media/" + MEDIA);
        assertEquals(200, picture.statusCode());
        assertEquals("GIF89a", picture.body());
        assertEquals("image/gif", picture.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("nosniff", picture.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals(404, page.app().get("/api/media/" + "1".repeat(32)).statusCode());
    }

    @Test
    @Order(9)
    void aDeletedSpaceLeavesNothingBehind() throws Exception {
        page.forgetEvents();
        assertEquals(204, call(VOICE, true).statusCode());
        relay.send(joins(ANA));
        page.await("call.state", data -> data.getAsJsonArray("members").size() == 2);
        relay.send("{\"t\":\"space.remove\",\"id\":\"" + SPACE + "\",\"reason\":\"deleted\"}");
        assertEquals("access", page.await("call.removed", data -> true).get("reason").getAsString());
        assertEquals("deleted", page.await("space.remove", data -> true).get("reason").getAsString());
        JsonObject state = page.stateWhen("the call to empty", s -> !s.getAsJsonObject("calls").has(VOICE));
        assertTrue(state.getAsJsonArray("spaces").isEmpty());
        assertTrue(peerIn(state, ANA).getAsJsonArray("spaces").isEmpty());
        assertFalse(state.getAsJsonObject("recent").has(TEXT));
        assertFalse(state.getAsJsonObject("unread").has(TEXT));
        assertEquals(404, page.app().get("/api/messages?chat=" + TEXT).statusCode());
        // Another peer's later presence cannot bring them into a channel this person no longer has.
        relay.send(joins(ANA));
        relay.send("{\"t\":\"server.settings\",\"settings\":{\"motd\":\"novo\"}}");
        page.await("server.settings", data -> "novo".equals(data.get("motd").getAsString()));
        assertFalse(page.state().getAsJsonObject("calls").has(VOICE));
    }

    @Test
    @Order(10)
    void deletingTheLastMessageAsksWhichOneIsLastNow() throws Exception {
        relay.send("{\"t\":\"chat.new\",\"message\":" + message(20, "publico", ANA, "apagar isto", "[]") + "}");
        page.await("chat.new", data -> data.get("seq").getAsInt() == 20);
        page.forgetEvents();
        relay.send("{\"t\":\"chat.delete\",\"id\":\"m20\",\"chat\":\"publico\"}");
        JsonObject unread = page.await("chat.unread", data -> true);
        assertFalse(unread.getAsJsonObject("recent").has("publico"));
    }

    @Test
    @Order(20)
    void whoeverEntersAGroupHearsOfTheCallAlreadyGoingOnThere() throws Exception {
        String group = Page.json(page.app().postJson("/api/groups", "{\"name\":\"Sala\"}").body()).get("id").getAsString();
        assertEquals(204, call(group, true).statusCode());
        relay.await("the group call", frame -> "route".equals(frame.get("t").getAsString()) && group.equals(frame.get("to").getAsString()));
        // Bia was known without the group: the server shows her again once she enters it.
        relay.send("{\"t\":\"peer\",\"peer\":" + peer(BIA, "Bia", "online", "[]").replace("[\"publico\"]",
                "[\"publico\",\"" + group + "\"]") + "}");
        JsonObject told = relay.await("the calls told to Bia", frame -> "route".equals(frame.get("t").getAsString())
                && BIA.equals(frame.get("to").getAsString()) && "rooms".equals(frame.getAsJsonObject("f").get("t").getAsString()));
        assertTrue(told.getAsJsonObject("f").toString().contains(group), told.toString());
        assertEquals(204, call(group, false).statusCode());
    }

    private static void choose(String rules) throws Exception {
        assertEquals(200, page.app().putJson("/api/settings", "{\"notify.chats\":\"" + rules + "\"}").statusCode());
    }

    private static HttpResponse<String> call(String room, boolean joined) throws Exception {
        return page.app().postJson("/api/call/state", "{\"room\":\"" + room + "\",\"joined\":" + joined + "}");
    }

    private static HttpResponse<String> upload(String kind, String data) throws Exception {
        return TestServer.HTTP.send(page.app().request("/api/media").header("X-Media-Kind", kind)
                .POST(HttpRequest.BodyPublishers.ofString(data)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject frame(String json) {
        return Page.json(json);
    }

    private static String joins(String person) {
        return "{\"t\":\"route\",\"from\":\"" + person + "\",\"f\":{\"t\":\"call\",\"room\":\"" + VOICE
                + "\",\"joined\":true,\"ring\":true}}";
    }

    private static String direct(String a, String b) {
        return "dm:" + (a.compareTo(b) <= 0 ? a + "+" + b : b + "+" + a);
    }

    private static String peer(String id, String name, String status, String spaces) {
        return "{\"id\":\"" + id + "\",\"pub\":\"x\",\"name\":\"" + name + "\",\"groups\":[\"publico\"],\"spaces\":" + spaces
                + ",\"status\":\"" + status + "\",\"statusText\":\"jogando\",\"accent\":\"#aa00ff\",\"avatar\":\"" + MEDIA
                + "\",\"banner\":\"\",\"profileAt\":1}";
    }

    private static String profile(String id, String status) {
        return "{\"id\":\"" + id + "\",\"name\":\"Eu\",\"bio\":\"\",\"statusText\":\"\",\"status\":\"" + status + "\"}";
    }

    private static String view(String owner, int mine, int defaults) {
        return "{\"id\":\"" + SPACE + "\",\"name\":\"Turma\",\"owner\":\"" + (mine == 1023 ? owner : ANA)
                + "\",\"defaultPermissions\":" + defaults + ",\"channels\":[{\"id\":\"" + TEXT
                + "\",\"name\":\"geral\",\"type\":\"text\"},{\"id\":\"" + VOICE + "\",\"name\":\"Voz\",\"type\":\"voice\"}],"
                + "\"roles\":[],\"memberCount\":2,\"me\":{\"permissions\":" + mine + ",\"roles\":[]}}";
    }

    private static String message(long seq, String chat, String from, String text, String mentions) {
        return "{\"id\":\"m" + seq + "\",\"seq\":" + seq + ",\"chat\":\"" + chat + "\",\"from\":\"" + from
                + "\",\"name\":\"Ana\",\"ts\":" + seq + ",\"text\":\"" + text + "\",\"mentions\":" + mentions
                + ",\"attachments\":[]}";
    }

    private static JsonObject peerIn(JsonObject state, String id) {
        return state.getAsJsonArray("peers").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(peer -> id.equals(peer.get("id").getAsString())).findFirst().orElseThrow();
    }
}
