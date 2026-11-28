package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * Two apps and the real network server, all on this computer with throwaway data: Ana in this process and Bruno in
 * another, going through spaces, channels, search, pictures, reports, the administrator's panel, voice channels and a
 * server restart. Skipped unless a server with spaces was built ({@code mvn -DskipTests package} inside {@code relay}).
 *
 * @author Angatu Sistemas
 */
@TestMethodOrder(OrderAnnotation.class)
class RelayEndToEndTest {

    private static final String PASSWORD = "e2e-" + UUID.randomUUID();

    private static Path work;
    private static Path relayJar;
    private static int relayPort;
    private static Process relay;
    private static Process other;
    private static Page ana;
    private static Page bruno;
    private static String anaId;
    private static String brunoId;

    private static String space;
    private static String text;
    private static String voice;
    private static String message;
    private static String invite;
    private static String report;

    @BeforeAll
    static void boot() throws Exception {
        Path built = Path.of(System.getProperty("angatu.test.relay", "relay/target"));
        Path jar = null;
        if (Files.isDirectory(built)) {
            try (Stream<Path> files = Files.list(built)) {
                jar = files.filter(f -> f.getFileName().toString().matches("angatu-voice-relay-.*\\.jar")).findFirst().orElse(null);
            }
        }
        assumeTrue(jar != null && Files.isDirectory(built.resolve("lib")) && knowsSpaces(jar),
                "no network server with spaces was built");
        // A copy, so that building the server again does not pull the files from under the running one.
        work = Files.createTempDirectory(Path.of("target").toAbsolutePath(), "e2e-");
        relayJar = Files.copy(jar, work.resolve(jar.getFileName()));
        Files.createDirectory(work.resolve("lib"));
        try (Stream<Path> libraries = Files.list(built.resolve("lib"))) {
            for (Path library : libraries.toList()) {
                Files.copy(library, work.resolve("lib").resolve(library.getFileName()));
            }
        }
        relayPort = freePort(19100);
        startRelay();
        String address = "ws://127.0.0.1:" + relayPort;

        ana = Page.open(TestServer.start(address));
        bruno = Page.open(startOtherApp(address));
        assertEquals(204, ana.app().putJson("/api/me", "{\"name\":\"Ana\"}").statusCode());
        assertEquals(204, bruno.app().putJson("/api/me", "{\"name\":\"Bruno\"}").statusCode());
        anaId = ana.stateWhen("Ana connected", RelayEndToEndTest::ready).getAsJsonObject("me").get("id").getAsString();
        brunoId = bruno.stateWhen("Bruno connected", RelayEndToEndTest::ready).getAsJsonObject("me").get("id").getAsString();
        ana.stateWhen("Ana sees Bruno", s -> online(s, brunoId));
    }

    @AfterAll
    static void stop() throws Exception {
        for (Process process : new Process[] {other, relay}) {
            if (process != null) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
        if (work != null) {
            try (Stream<Path> files = Files.walk(work)) {
                files.sorted(Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
            }
        }
    }

    @Test
    @Order(1)
    void aSpaceIsCreatedAndJoinedByInvite() throws Exception {
        JsonObject created = net(ana, "space.create", "{\"name\":\"Turma\",\"description\":\"ponta a ponta\"}")
                .getAsJsonObject("space");
        space = created.get("id").getAsString();
        text = channel(created, "text");
        voice = channel(created, "voice");
        ana.await("space.update", view -> space.equals(view.get("id").getAsString()));
        assertEquals(space, spaces(ana).getFirst().get("id").getAsString());
        invite = net(ana, "space.invite", "{\"space\":\"" + space + "\"}").get("invite").getAsString();

        JsonObject preview = net(bruno, "space.preview", "{\"invite\":\"" + invite + "\"}").getAsJsonObject("preview");
        assertEquals("Turma", preview.get("name").getAsString());
        assertEquals(space, net(bruno, "space.join", "{\"invite\":\"" + invite + "\"}").getAsJsonObject("space").get("id").getAsString());
        assertEquals(space, spaces(bruno).getFirst().get("id").getAsString());
        ana.await("space.members", data -> space.equals(data.get("space").getAsString()));
        ana.stateWhen("Bruno in the space", s -> shares(s, brunoId, space));
        bruno.stateWhen("Ana in the space", s -> shares(s, anaId, space));
        assertEquals(2, net(ana, "space.members", "{\"space\":\"" + space + "\"}").getAsJsonArray("members").size());
        assertEquals(2, spaces(ana).getFirst().get("memberCount").getAsInt());
    }

    @Test
    @Order(2)
    void aChannelMessageArrivesIsCountedAndIsFound() throws Exception {
        bruno.forgetEvents();
        HttpResponse<String> sent = ana.app().postJson("/api/messages", "{\"chat\":\"" + text
                + "\",\"text\":\"Reunião amanhã <@" + brunoId + ">\",\"nonce\":\"e2e-message-1\",\"attachments\":[]}");
        assertEquals(201, sent.statusCode(), sent.body());
        message = Page.json(sent.body()).get("id").getAsString();
        JsonObject arrived = bruno.await("chat.new", data -> message.equals(data.get("id").getAsString()));
        assertEquals(text, arrived.get("chat").getAsString());
        assertFalse(arrived.get("mine").getAsBoolean());
        JsonObject state = bruno.state();
        assertEquals(1, state.getAsJsonObject("unread").getAsJsonObject(text).get("mentions").getAsInt());
        assertEquals("Ana", state.getAsJsonObject("recent").getAsJsonObject(text).get("name").getAsString());
        JsonObject history = Page.json(bruno.app().get("/api/messages?chat=" + text).body());
        assertEquals(message, history.getAsJsonArray("messages").get(0).getAsJsonObject().get("id").getAsString());

        // Without capitals or accents.
        JsonObject found = net(bruno, "chat.search", "{\"q\":\"REUNIAO\"}");
        JsonObject first = found.getAsJsonArray("messages").get(0).getAsJsonObject();
        assertEquals(message, first.get("id").getAsString());
        assertEquals(text, first.get("chat").getAsString());
        assertFalse(first.get("mine").getAsBoolean());

        JsonObject forwarded = net(ana, "chat.forward", "{\"id\":\"" + message + "\",\"chats\":[\"dm:" + brunoId
                + "\"],\"nonce\":\"e2e-forward-1\"}").getAsJsonArray("messages").get(0).getAsJsonObject();
        assertEquals("dm:" + brunoId, forwarded.get("chat").getAsString());
        assertTrue(forwarded.get("mine").getAsBoolean() && forwarded.get("forwarded").getAsBoolean());
        JsonObject direct = bruno.await("chat.new", data -> data.has("forwarded"));
        assertEquals("dm:" + anaId, direct.get("chat").getAsString());
    }

    @Test
    @Order(3)
    void anAnimatedProfilePictureReachesTheOthers() throws Exception {
        byte[] gif = gif();
        HttpResponse<String> uploaded = upload(ana, "avatar", gif);
        assertEquals(201, uploaded.statusCode(), uploaded.body());
        assertTrue(Page.json(uploaded.body()).get("animated").getAsBoolean(), uploaded.body());
        String avatar = Page.json(uploaded.body()).get("id").getAsString();
        bruno.forgetEvents();
        JsonObject profile = net(ana, "profile.set", "{\"avatar\":\"" + avatar
                + "\",\"bio\":\"Gosto de GIF\",\"statusText\":\"no ar\",\"accent\":\"#aa00ff\",\"status\":\"idle\"}")
                .getAsJsonObject("profile");
        assertEquals(avatar, profile.get("avatar").getAsString());
        assertEquals(avatar, ana.state().getAsJsonObject("profile").get("avatar").getAsString());
        assertEquals("Gosto de GIF", bruno.await("profile.update", data -> anaId.equals(data.get("id").getAsString()))
                .get("bio").getAsString());
        JsonObject seen = bruno.stateWhen("Ana's picture", s -> avatar.equals(peer(s, anaId).get("avatarMedia").getAsString()));
        assertEquals("idle", peer(seen, anaId).get("status").getAsString());
        assertEquals("no ar", peer(seen, anaId).get("statusText").getAsString());
        assertEquals("#aa00ff", peer(seen, anaId).get("accent").getAsString());
        HttpResponse<byte[]> picture = TestServer.HTTP.send(bruno.app().request("/api/media/" + avatar).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, picture.statusCode());
        assertArrayEquals(gif, picture.body());
        assertEquals("Gosto de GIF", net(bruno, "profile.get", "{\"id\":\"" + anaId + "\"}")
                .getAsJsonObject("profile").get("bio").getAsString());

        String icon = Page.json(upload(ana, "icon", gif).body()).get("id").getAsString();
        net(ana, "space.media", "{\"space\":\"" + space + "\",\"kind\":\"icon\",\"media\":\"" + icon + "\"}");
        bruno.await("space.update", view -> icon.equals(view.get("icon").getAsString()));
        assertEquals(415, upload(bruno, "avatar", "not a picture".getBytes()).statusCode());
        // Someone else's picture cannot be taken.
        HttpResponse<String> theirs = bruno.app().postJson("/api/net/profile.set", "{\"avatar\":\"" + avatar + "\"}");
        assertEquals(400, theirs.statusCode(), theirs.body());
    }

    @Test
    @Order(4)
    void aReportReachesTheAdministratorsPanel() throws Exception {
        HttpResponse<String> early = ana.app().postJson("/api/net/admin.overview", "{}");
        assertEquals(400, early.statusCode(), early.body());
        HttpResponse<String> login = ana.app().postJson("/api/admin/login", "{\"password\":\"" + PASSWORD + "\"}");
        assertEquals(200, login.statusCode(), login.body());
        ana.stateWhen("administrator", s -> s.getAsJsonObject("me").getAsJsonObject("admin").get("active").getAsBoolean());
        ana.forgetEvents();

        report = net(bruno, "report.create", "{\"message\":\"" + message + "\",\"reason\":\"conteúdo de teste\"}")
                .get("id").getAsString();
        JsonObject event = ana.await("admin.report", data -> report.equals(data.getAsJsonObject("report").get("id").getAsString()));
        assertEquals(1, event.get("openReports").getAsInt());
        assertEquals(text, event.getAsJsonObject("report").get("chat").getAsString());

        JsonObject overview = net(ana, "admin.overview", "{}");
        assertEquals(2, overview.get("online").getAsInt());
        assertEquals(1, overview.get("spaces").getAsInt());
        assertEquals(1, overview.get("openReports").getAsInt());
        JsonObject listed = net(ana, "admin.reports", "{\"status\":\"open\"}").getAsJsonArray("reports").get(0).getAsJsonObject();
        assertEquals("Bruno", listed.get("reporterName").getAsString());
        assertTrue(listed.get("mine").getAsBoolean());
        assertEquals("resolved", net(ana, "admin.report.resolve", "{\"id\":\"" + report
                + "\",\"status\":\"resolved\",\"note\":\"ok\"}").getAsJsonObject("report").get("status").getAsString());
        assertEquals(1, net(ana, "admin.people", "{\"q\":\"brun\"}").getAsJsonArray("people").size());
        assertEquals(space, net(ana, "admin.spaces", "{}").getAsJsonArray("spaces").get(0).getAsJsonObject().get("id").getAsString());
        assertFalse(net(ana, "admin.audit", "{}").getAsJsonArray("entries").isEmpty());
        assertTrue(net(ana, "admin.settings.get", "{}").getAsJsonObject("settings").has("sendsPerTenSeconds"));
        net(ana, "admin.settings.set", "{\"motd\":\"Bem-vindos\"}");
        bruno.await("server.settings", data -> "Bem-vindos".equals(data.get("motd").getAsString()));
        assertEquals("Bem-vindos", bruno.state().getAsJsonObject("server").get("motd").getAsString());
        assertEquals(400, bruno.app().postJson("/api/net/admin.overview", "{}").statusCode());
    }

    @Test
    @Order(5)
    void aVoiceChannelIsSharedAndLostWithThePermissionToConnect() throws Exception {
        ana.forgetEvents();
        bruno.forgetEvents();
        assertEquals(204, call(bruno, voice, true).statusCode());
        ana.stateWhen("Bruno in voice", s -> inCall(s, voice, brunoId));
        assertEquals(204, call(ana, voice, true).statusCode());
        bruno.stateWhen("Ana in voice", s -> inCall(s, voice, anaId) && inCall(s, voice, brunoId));
        assertTrue(ana.state().getAsJsonArray("incoming").isEmpty());
        assertTrue(bruno.state().getAsJsonArray("incoming").isEmpty());
        // Signals pass between the two in a voice channel.
        HttpResponse<String> signal = ana.app().postJson("/api/call/signal", "{\"room\":\"" + voice + "\",\"to\":\"" + brunoId
                + "\",\"kind\":\"state\",\"data\":{\"state\":{}}}");
        assertEquals(204, signal.statusCode(), signal.body());
        bruno.await("call.signal", data -> voice.equals(data.get("room").getAsString()));

        net(ana, "space.update", "{\"space\":\"" + space + "\",\"defaultPermissions\":128}");
        assertEquals("access", bruno.await("call.removed", data -> voice.equals(data.get("room").getAsString()))
                .get("reason").getAsString());
        ana.stateWhen("Bruno out of voice", s -> !inCall(s, voice, brunoId) && inCall(s, voice, anaId));
        HttpResponse<String> denied = call(bruno, voice, true);
        assertEquals(400, denied.statusCode());
        assertTrue(denied.body().contains("permissão"), denied.body());
        assertFalse(ana.saw("call.missed") || bruno.saw("call.missed"));

        net(ana, "space.update", "{\"space\":\"" + space + "\",\"defaultPermissions\":896}");
        bruno.await("space.update", view -> view.get("defaultPermissions").getAsInt() == 896);
        assertEquals(204, call(bruno, voice, true).statusCode());
        ana.stateWhen("Bruno back", s -> inCall(s, voice, brunoId));
    }

    @Test
    @Order(6)
    void invisibleMeansOutOfEveryCall() throws Exception {
        bruno.forgetEvents();
        net(bruno, "profile.set", "{\"status\":\"invisible\"}");
        assertEquals("invisible", bruno.await("call.removed", data -> true).get("reason").getAsString());
        ana.stateWhen("Bruno hidden", s -> !online(s, brunoId) && !inCall(s, voice, brunoId));
        assertEquals(400, call(bruno, voice, true).statusCode());
        net(bruno, "profile.set", "{\"status\":\"online\"}");
        ana.stateWhen("Bruno shown", s -> online(s, brunoId) && shares(s, brunoId, space));
        assertEquals(204, call(bruno, voice, true).statusCode());
        // Ana's call is told to someone who shows up again.
        bruno.stateWhen("Ana still there", s -> inCall(s, voice, anaId) && inCall(s, voice, brunoId));
    }

    @Test
    @Order(7)
    void afterAServerRestartBothSeeTheSameAgain() throws Exception {
        relay.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
        ana.stateWhen("Ana disconnected", s -> !s.getAsJsonObject("net").get("connected").getAsBoolean());
        // What was last known stays while the connection is down, and requests say why they cannot be made.
        assertEquals(space, spaces(ana).getFirst().get("id").getAsString());
        assertEquals(503, ana.app().postJson("/api/net/space.list", "{}").statusCode());
        startRelay();
        for (Page page : new Page[] {ana, bruno}) {
            JsonObject state = page.stateWhen("reconnected", s -> ready(s) && inCall(s, voice, anaId) && inCall(s, voice, brunoId)
                    && s.getAsJsonObject("recent").has(text));
            assertEquals(space, state.getAsJsonArray("spaces").get(0).getAsJsonObject().get("id").getAsString());
            assertEquals("Bem-vindos", state.getAsJsonObject("server").get("motd").getAsString());
            assertTrue(state.getAsJsonArray("incoming").isEmpty());
        }
        assertFalse(ana.saw("call.removed"));
    }

    @Test
    @Order(8)
    void whoeverIsBannedLeavesTheCallAndTheSpace() throws Exception {
        bruno.forgetEvents();
        net(ana, "space.ban", "{\"space\":\"" + space + "\",\"person\":\"" + brunoId + "\",\"reason\":\"teste\"}");
        assertEquals("access", bruno.await("call.removed", data -> true).get("reason").getAsString());
        assertEquals("banned", bruno.await("space.remove", data -> true).get("reason").getAsString());
        ana.stateWhen("Bruno gone", s -> !inCall(s, voice, brunoId) && !shares(s, brunoId, space));
        JsonObject state = bruno.stateWhen("Bruno out", s -> !s.getAsJsonObject("calls").has(voice));
        assertTrue(state.getAsJsonArray("spaces").isEmpty());
        assertFalse(state.getAsJsonObject("recent").has(text));
        assertFalse(shares(state, anaId, space));
        assertEquals(404, bruno.app().get("/api/messages?chat=" + text).statusCode());
        HttpResponse<String> again = bruno.app().postJson("/api/net/space.join", "{\"invite\":\"" + invite + "\"}");
        assertEquals("Você foi banido deste servidor.", again.body());
        assertEquals(brunoId, net(ana, "space.bans", "{\"space\":\"" + space + "\"}").getAsJsonArray("bans").get(0)
                .getAsJsonObject().get("id").getAsString());

        net(ana, "admin.space.delete", "{\"space\":\"" + space + "\",\"confirm\":\"Turma\"}");
        ana.await("space.remove", data -> "deleted".equals(data.get("reason").getAsString()));
        assertEquals("access", ana.await("call.removed", data -> true).get("reason").getAsString());
        JsonObject empty = ana.state();
        assertTrue(empty.getAsJsonArray("spaces").isEmpty());
        assertFalse(empty.getAsJsonObject("calls").has(voice));
    }

    @Test
    @Order(9)
    void nothingFailedBehindTheScenes() throws Exception {
        for (String log : new String[] {"other.log", "relay.log"}) {
            List<String> failures = Files.readString(work.resolve(log), StandardCharsets.ISO_8859_1).lines()
                    .filter(line -> line.contains("Exception") && !line.contains("server link error")
                            && !line.contains("server not reached") || line.contains("not handled") || line.contains("failed")
                            || line.contains("STATUS=500"))
                    .toList();
            assertEquals(List.of(), failures, log);
        }
    }

    private static boolean knowsSpaces(Path jar) throws IOException {
        try (JarFile archive = new JarFile(jar.toFile())) {
            return archive.getEntry("br/com/angatusistemas/voicerelay/services/SpaceService.class") != null;
        }
    }

    private static boolean ready(JsonObject state) {
        return state.getAsJsonObject("net").get("connected").getAsBoolean() && state.has("spaces") && state.has("profile");
    }

    private static boolean online(JsonObject state, String id) {
        return peers(state).anyMatch(p -> id.equals(p.get("id").getAsString()) && p.get("online").getAsBoolean());
    }

    private static Stream<JsonObject> peers(JsonObject state) {
        return state.getAsJsonArray("peers").asList().stream().map(JsonElement::getAsJsonObject);
    }

    private static JsonObject peer(JsonObject state, String id) {
        return peers(state).filter(p -> id.equals(p.get("id").getAsString())).findFirst().orElseThrow();
    }

    private static boolean shares(JsonObject state, String id, String spaceId) {
        return peers(state).anyMatch(p -> id.equals(p.get("id").getAsString())
                && p.getAsJsonArray("spaces").asList().stream().anyMatch(s -> s.getAsString().equals(spaceId)));
    }

    private static boolean inCall(JsonObject state, String room, String id) {
        JsonObject calls = state.getAsJsonObject("calls");
        return calls.has(room) && calls.getAsJsonArray(room).asList().stream().anyMatch(m -> m.getAsString().equals(id));
    }

    private static List<JsonObject> spaces(Page page) throws Exception {
        return page.state().getAsJsonArray("spaces").asList().stream().map(JsonElement::getAsJsonObject).toList();
    }

    private static String channel(JsonObject view, String type) {
        return view.getAsJsonArray("channels").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(c -> type.equals(c.get("type").getAsString())).findFirst().orElseThrow().get("id").getAsString();
    }

    private static JsonObject net(Page page, String type, String body) throws Exception {
        HttpResponse<String> response = page.app().postJson("/api/net/" + type, body);
        assertEquals(200, response.statusCode(), type + ": " + response.body());
        return Page.json(response.body());
    }

    private static HttpResponse<String> call(Page page, String room, boolean joined) throws Exception {
        return page.app().postJson("/api/call/state", "{\"room\":\"" + room + "\",\"joined\":" + joined + "}");
    }

    private static HttpResponse<String> upload(Page page, String kind, byte[] data) throws Exception {
        return TestServer.HTTP.send(page.app().request("/api/media").header("X-Media-Kind", kind)
                .POST(HttpRequest.BodyPublishers.ofByteArray(data)).build(), HttpResponse.BodyHandlers.ofString());
    }

    // Two frames, so that it is an animation.
    private static byte[] gif() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
            for (int shade : new int[] {0x102030, 0xe0a040}) {
                BufferedImage frame = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
                frame.setRGB(0, 0, 64, 64, IntStream.generate(() -> shade).limit(64 * 64).toArray(), 0, 64);
                writer.writeToSequence(new IIOImage(frame, null, null), null);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static void startRelay() throws Exception {
        ProcessBuilder builder = new ProcessBuilder(java(), "-Djdk.net.unixdomain.tmpdir=" + work,
                "-Dangatu.db=" + work.resolve("relay.db"), "-Dangatu.offline.grace=500", "-jar", relayJar.toString());
        builder.environment().put("PORT", String.valueOf(relayPort));
        builder.environment().put("ADMIN_PASSWORD", PASSWORD);
        relay = builder.directory(work.toFile()).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(work.resolve("relay.log").toFile())).start();
        HttpRequest health = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + relayPort + "/health")).build();
        Page.until("the server to answer", () -> {
            try {
                return TestServer.HTTP.send(health, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
            } catch (IOException e) {
                return false;
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    // The second app is the development preview in a process of its own: the app keeps one identity per process.
    private static TestServer startOtherApp(String relayAddress) throws Exception {
        int port = freePort(19200);
        Path boot = work.resolve("boot.txt");
        other = new ProcessBuilder(java(), "--enable-native-access=ALL-UNNAMED", "-Djdk.net.unixdomain.tmpdir=" + work,
                "-Dangatu.db=" + work.resolve("other.db"), "-Dangatu.data=" + work.resolve("other-data"),
                "-Dangatu.local=" + work.resolve("other-local"), "-Dangatu.server=" + relayAddress,
                "-Dangatu.preview.port=" + port, "-Dangatu.preview.file=" + boot,
                "-cp", System.getProperty("java.class.path"), "br.com.angatusistemas.voice.DevPreview")
                .redirectErrorStream(true).redirectOutput(work.resolve("other.log").toFile()).start();
        Page.until("the second app to start", () -> Files.exists(boot) && boot.toFile().length() > 0);
        return TestServer.signIn(URI.create(Files.readString(boot).strip()));
    }

    private static String java() {
        return Path.of(System.getProperty("java.home"), "bin", "java").toString();
    }

    private static int freePort(int from) throws IOException {
        for (int port = from; port < from + 100; port++) {
            try (ServerSocket probe = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
                return probe.getLocalPort();
            } catch (IOException taken) {
                // The next one.
            }
        }
        throw new IOException("no free port from " + from);
    }
}
