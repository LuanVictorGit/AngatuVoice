package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Attachment;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.services.AttachmentStore;
import br.com.angatusistemas.voicerelay.services.MessageStore;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Hostile use of the real server: requests arriving at the same instant against every limit, ways around a silence,
 * forwarded files against the attachment ceiling, and transfers that never end.
 *
 * @author Angatu Sistemas
 */
class HardeningTest {

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("angatu.admin.password", TestClient.ADMIN_PASSWORD);
        TestClient.startServer();
    }

    private static TestClient person(String name) throws Exception {
        return TestClient.modern(name, "[]").ready();
    }

    private static List<TestClient> devices(TestClient first, int count) throws Exception {
        List<TestClient> devices = new ArrayList<>(count);
        devices.add(first);
        while (devices.size() < count) {
            devices.add(first.secondDevice().connect("Mesma", "[]", true, true).ready());
        }
        return devices;
    }

    /* Every call starts at the same instant, as a script firing many requests at once would. */
    private static <T> List<T> together(int count, IntFunction<Callable<T>> calls) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> running = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                Callable<T> call = calls.apply(i);
                running.add(executor.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>(count);
            for (Future<T> future : running) {
                try {
                    results.add(future.get());
                } catch (ExecutionException e) {
                    throw new AssertionError(e.getCause());
                }
            }
            return results;
        }
    }

    private static String attach(String chat, String attachment) {
        return "\"chat\":\"" + chat + "\",\"nonce\":\"" + TestClient.nonce() + "\",\"attachments\":[\"" + attachment + "\"]";
    }

    private static String textFile(TestClient who, String name) throws Exception {
        HttpResponse<byte[]> answer = who.upload(name, "text/plain", ("conteudo " + name).getBytes(StandardCharsets.UTF_8));
        assertEquals(201, answer.statusCode());
        return TestClient.json(answer.body()).get("id").getAsString();
    }

    // Every file a message of this person shows is its own, and every file bound to a message is shown by it.
    private static void assertFilesConsistent(String owner) {
        for (Attachment attachment : Saveable.findAll(Attachment.class)) {
            if (attachment.getMessage() == null || !owner.equals(attachment.getOwner())) {
                continue;
            }
            StoredMessage message = Saveable.findById(StoredMessage.class, attachment.getMessage());
            assertTrue(message != null, "a file bound to a message that no longer exists: " + attachment.getName());
            assertTrue(message.getAttachments().stream().anyMatch(ref -> ref.id().equals(attachment.getId())),
                    "a file bound to a message that does not show it: " + attachment.getName());
        }
        for (StoredMessage message : Saveable.findAll(StoredMessage.class)) {
            if (!owner.equals(message.getSender())) {
                continue;
            }
            message.getAttachments().stream().filter(ref -> !ref.expired()).forEach(ref -> {
                Attachment attachment = Saveable.findById(Attachment.class, ref.id());
                assertTrue(attachment != null && message.getId().equals(attachment.getMessage()),
                        "message " + message.getId() + " shows a file that is not its own: " + ref.name());
            });
        }
    }

    @Test
    void forwardedCopiesDoNotCountTwiceAgainstTheAttachmentCeiling() throws Exception {
        TestClient ana = person("Ana");
        TestClient bia = person("Bia");
        TestClient cid = person("Cid");
        byte[] body = new byte[300_000];
        String file = TestClient.json(ana.upload("grande.bin", "application/octet-stream", body).body()).get("id").getAsString();
        JsonObject original = ana.ok("chat.send", attach("publico", file)).getAsJsonObject("message");
        long before = AttachmentStore.measure();
        long running = AttachmentStore.bytes();
        List<JsonObject> copies = ana.ok("chat.forward", "\"id\":\"" + original.get("id").getAsString() + "\",\"nonce\":\""
                + TestClient.nonce() + "\",\"chats\":[\"publico\",\"dm:" + bia.id + "\",\"dm:" + cid.id + "\"]")
                .getAsJsonArray("messages").asList().stream().map(m -> m.getAsJsonObject()).toList();
        assertEquals(before, AttachmentStore.measure(), "the same bytes under other names take no more room");
        assertEquals(running, AttachmentStore.bytes());

        // The original goes: the copies keep the bytes, which still count once.
        ana.ok("chat.delete", "\"id\":\"" + original.get("id").getAsString() + "\"");
        assertEquals(before, AttachmentStore.measure());
        assertEquals(running, AttachmentStore.bytes());
        String copy = copies.get(1).getAsJsonArray("attachments").get(0).getAsJsonObject().get("id").getAsString();
        assertEquals(body.length, bia.get("/api/files/" + copy).body().length);
        for (JsonObject message : copies) {
            ana.ok("chat.delete", "\"id\":\"" + message.get("id").getAsString() + "\"");
        }
        assertEquals(before - body.length, AttachmentStore.measure(), "the last name takes the bytes with it");
        assertEquals(running - body.length, AttachmentStore.bytes());
    }

    @Test
    void leavingAndComingBackDoesNotEndASilenceInASpace() throws Exception {
        TestClient owner = person("Dona");
        TestClient noisy = person("Barulho");
        JsonObject view = SpaceTest.create(owner, "Silencio");
        String space = SpaceTest.id(view);
        String channel = SpaceTest.channel(view, "text");
        SpaceTest.join(noisy, owner, space);
        owner.ok("space.mute", "\"space\":\"" + space + "\",\"person\":\"" + noisy.id + "\",\"minutes\":60");
        String invite = SpaceTest.invite(noisy, space);

        noisy.ok("space.leave", "\"space\":\"" + space + "\"");
        JsonObject back = noisy.ok("space.join", "\"invite\":\"" + invite + "\"").getAsJsonObject("space");
        assertTrue(back.getAsJsonObject("me").get("mutedUntil").getAsLong() > System.currentTimeMillis());
        assertEquals("Você foi silenciado neste servidor e não pode enviar, editar nem reagir por enquanto.",
                noisy.refused("chat.send", "\"chat\":\"" + channel + "\",\"nonce\":\"" + TestClient.nonce() + "\",\"text\":\"voltei\""));

        owner.ok("space.kick", "\"space\":\"" + space + "\",\"person\":\"" + noisy.id + "\"");
        back = noisy.ok("space.join", "\"invite\":\"" + invite + "\"").getAsJsonObject("space");
        assertTrue(back.getAsJsonObject("me").get("mutedUntil").getAsLong() > System.currentTimeMillis(), "a kick keeps it too");

        // Lifted by a moderator, it stays lifted.
        owner.ok("space.mute", "\"space\":\"" + space + "\",\"person\":\"" + noisy.id + "\",\"minutes\":0");
        noisy.ok("space.leave", "\"space\":\"" + space + "\"");
        back = noisy.ok("space.join", "\"invite\":\"" + invite + "\"").getAsJsonObject("space");
        assertEquals(0, back.getAsJsonObject("me").get("mutedUntil").getAsLong());
    }

    @Test
    void aTextFileReplacedTwiceAtOnceLeavesNoStrayFile() throws Exception {
        for (int round = 0; round < 8; round++) {
            List<TestClient> two = devices(person("Editora " + round), 2);
            String old = textFile(two.get(0), "a.txt");
            String id = two.get(0).ok("chat.send", attach("publico", old)).getAsJsonObject("message").get("id").getAsString();
            List<String> fresh = List.of(textFile(two.get(0), "b.txt"), textFile(two.get(0), "c.txt"));
            together(2, i -> () -> two.get(i).ask("chat.replaceFile",
                    "\"id\":\"" + id + "\",\"file\":\"" + old + "\",\"with\":\"" + fresh.get(i) + "\""));
            assertFilesConsistent(two.get(0).id);
        }
    }

    @Test
    void aFileTakenByAMessageAndByAReplacementAtOnceEndsInOnlyOne() throws Exception {
        for (int round = 0; round < 8; round++) {
            List<TestClient> two = devices(person("Dupla " + round), 2);
            String old = textFile(two.get(0), "a.txt");
            String id = two.get(0).ok("chat.send", attach("publico", old)).getAsJsonObject("message").get("id").getAsString();
            String fresh = textFile(two.get(0), "b.txt");
            together(2, i -> () -> i == 0
                    ? two.get(0).ask("chat.replaceFile", "\"id\":\"" + id + "\",\"file\":\"" + old + "\",\"with\":\"" + fresh + "\"")
                    : two.get(1).ask("chat.send", attach("publico", fresh)));
            assertFilesConsistent(two.get(0).id);
        }
    }

    @Test
    void deletingAMessageWhileItsFileIsReplacedLeavesNoStrayFile() throws Exception {
        for (int round = 0; round < 8; round++) {
            List<TestClient> two = devices(person("Apaga " + round), 2);
            String old = textFile(two.get(0), "a.txt");
            String id = two.get(0).ok("chat.send", attach("publico", old)).getAsJsonObject("message").get("id").getAsString();
            String fresh = textFile(two.get(0), "b.txt");
            together(2, i -> () -> i == 0
                    ? two.get(0).ask("chat.replaceFile", "\"id\":\"" + id + "\",\"file\":\"" + old + "\",\"with\":\"" + fresh + "\"")
                    : two.get(1).ask("chat.delete", "\"id\":\"" + id + "\""));
            assertFilesConsistent(two.get(0).id);
        }
    }

    @Test
    void pinsArrivingTogetherStopAtFifty() throws Exception {
        String group = "g_00000000000000f1";
        String proof = "[{\"id\":\"" + group + "\",\"token\":\"" + "f".repeat(64) + "\"}]";
        List<TestClient> people = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            people.add(TestClient.modern("Fixa " + i, proof).ready());
        }
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 61; i++) {
            StoredMessage message = new StoredMessage();
            message.setChat(group);
            message.setSender(people.getFirst().id);
            message.setText("m" + i);
            message.setPinned(i < 49 ? i + 1 : 0);
            ids.add(Saveable.computeInTransaction(() -> MessageStore.insert(message)).getId());
        }
        together(12, i -> () -> people.get(i).ask("chat.pin", "\"id\":\"" + ids.get(49 + i) + "\",\"on\":true"));
        assertEquals(50, people.getFirst().ok("chat.pins", "\"chat\":\"" + group + "\"").getAsJsonArray("messages").size());
        assertEquals(50, Saveable.findAll(StoredMessage.class).stream()
                .filter(m -> group.equals(m.getChat()) && m.getPinned() > 0).count());
    }

    @Test
    void passwordGuessesArrivingTogetherStillStopAtFive() throws Exception {
        List<TestClient> guessers = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            guessers.add(person("Chute " + i));
        }
        List<String> answers = together(40, i -> () -> guessers.get(i).refused("admin.login", "\"password\":\"errada " + i + "\""));
        assertEquals(5, answers.stream().filter("Senha incorreta."::equals).count(), answers.toString());
    }

    @Test
    void reportsArrivingTogetherStillStopAtFive() throws Exception {
        List<TestClient> targets = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            targets.add(person("Alvo " + i));
        }
        List<TestClient> reporter = devices(person("Denuncia"), 12);
        List<JsonObject> answers = together(12, i -> () -> reporter.get(i).ask("report.create",
                "\"person\":\"" + targets.get(i).id + "\",\"reason\":\"motivo repetido\""));
        assertEquals(5, answers.stream().filter(a -> a.get("ok").getAsBoolean()).count(), answers.toString());
    }

    @Test
    void uploadsArrivingTogetherStillStopAtTwentyWaiting() throws Exception {
        TestClient greedy = person("Gulosa");
        List<Integer> statuses = together(40, i -> () -> {
            try {
                return greedy.upload("f" + i + ".bin", "application/octet-stream", new byte[200_000]).statusCode();
            } catch (IOException e) {
                // Refused before the body was read, the server may close the connection under the client.
                return 0;
            }
        });
        long waiting = Saveable.findAll(Attachment.class).stream()
                .filter(a -> greedy.id.equals(a.getOwner()) && a.getMessage() == null).count();
        assertTrue(waiting <= 20, waiting + " files waiting: " + statuses);
        assertEquals(waiting, statuses.stream().filter(s -> s == 201).count());
    }

    @Test
    void downloadsNobodyReadsDoNotStopTheServer() throws Exception {
        TestClient ana = new TestClient().connect("Lenta", "[]", true, true, "203.0.113.7").ready();
        TestClient bia = new TestClient().connect("Outra", "[]", true, true, "203.0.113.8").ready();
        byte[] body = new byte[20 * 1024 * 1024];
        String file = TestClient.json(ana.upload("filme.bin", "application/octet-stream", body).body()).get("id").getAsString();
        ana.ok("chat.send", attach("publico", file));
        String request = "GET /api/files/" + file + " HTTP/1.1\r\nHost: relay\r\nX-AV-Token: " + ana.welcome.get("http").getAsString()
                + "\r\n\r\n";
        List<Socket> stuck = new ArrayList<>();
        try {
            for (int i = 0; i < 200; i++) {
                stuck.add(stalled(request));
            }
            Thread.sleep(1500);
            long started = System.currentTimeMillis();
            ana.ok("chat.history", "\"chat\":\"publico\",\"limit\":1");
            // A new connection starts as an ordinary request, so it needs a free server thread too.
            person("Chegando").ok("chat.history", "\"chat\":\"publico\",\"limit\":1");
            HttpResponse<byte[]> other = bia.get("/api/files/" + file);
            assertEquals(200, other.statusCode());
            assertEquals(body.length, other.body().length);
            assertTrue(System.currentTimeMillis() - started < 8000, "everyone else is served while one address hangs");
            HttpResponse<byte[]> refused = ana.get("/api/files/" + file);
            assertEquals(503, refused.statusCode());
            assertTrue(new String(refused.body(), StandardCharsets.UTF_8).contains("transferências"));
        } finally {
            for (Socket socket : stuck) {
                socket.close();
            }
        }
        // The slots come back as soon as the connections are gone.
        HttpResponse<byte[]> after = null;
        for (int i = 0; i < 50 && (after == null || after.statusCode() != 200); i++) {
            Thread.sleep(200);
            after = ana.get("/api/files/" + file);
        }
        assertEquals(200, after.statusCode());
        assertEquals(body.length, after.body().length);
        Files.deleteIfExists(AttachmentStore.path(file));
    }

    @Test
    void picturesThatLieAboutTheirFramesAreRefused() throws Exception {
        TestClient painter = person("Pintora");
        assertEquals(201, painter.picture("avatar", Pictures.animatedWebp(64, 64)).statusCode());
        assertEquals(415, painter.picture("avatar", Pictures.animatedWebp(64, 64, 16_000, 16_000)).statusCode());
        assertEquals(415, painter.picture("avatar", Pictures.animatedWebp(64, 64, 32, 64)).statusCode());
        assertEquals(201, painter.picture("avatar", Pictures.gif(4, 4, 1500)).statusCode());
        assertEquals(415, painter.picture("avatar", Pictures.gif(4, 4, 1501)).statusCode());
    }

    @Test
    void aRepeatedSendIsLookedUpByItsNonceAlone() throws Exception {
        try (Connection database = DriverManager.getConnection("jdbc:sqlite:" + Saveable.databasePath());
                PreparedStatement plan = database.prepareStatement("EXPLAIN QUERY PLAN " + MessageStore.BY_NONCE)) {
            plan.setString(1, "nonce");
            plan.setString(2, "sender");
            try (ResultSet rows = plan.executeQuery()) {
                assertTrue(rows.next());
                assertTrue(rows.getString("detail").contains("idx_storedmessages_nonce"), rows.getString("detail"));
            }
        }
    }

    @Test
    void joiningAVoiceChannelCannotBeDisguised() throws Exception {
        TestClient owner = person("Regente");
        TestClient listener = person("Ouvinte");
        JsonObject view = SpaceTest.create(owner, "Coral");
        String space = SpaceTest.id(view);
        String voice = SpaceTest.channel(view, "voice");
        SpaceTest.join(listener, owner, space);
        owner.ok("space.update", "\"space\":\"" + space + "\",\"defaultPermissions\":128");
        owner.frames.clear();
        for (String joined : List.of("true", "\"true\"", "[true]", "[\"true\"]", "1", "null")) {
            listener.send("{\"t\":\"route\",\"to\":\"" + voice + "\",\"f\":{\"t\":\"call\",\"room\":\"" + voice + "\",\"joined\":" + joined
                    + "}}");
        }
        assertFalse(owner.received("route", 700), "someone without the permission to connect entered the call");
        listener.send("{\"t\":\"route\",\"to\":\"" + voice + "\",\"f\":{\"t\":\"call\",\"room\":\"" + voice + "\",\"joined\":false}}");
        assertEquals(false, owner.next("route").getAsJsonObject("f").get("joined").getAsBoolean(), "leaving is always told");
    }

    // A connection that asks for something and never reads the answer.
    private static Socket stalled(String request) throws IOException {
        Socket socket = new Socket();
        socket.setReceiveBufferSize(4096);
        String[] address = TestClient.base.split(":");
        socket.connect(new InetSocketAddress(address[0], Integer.parseInt(address[1])), 5000);
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return socket;
    }
}
