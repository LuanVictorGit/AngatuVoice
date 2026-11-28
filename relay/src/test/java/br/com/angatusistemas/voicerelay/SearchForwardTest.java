package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Attachment;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.services.AttachmentStore;
import br.com.angatusistemas.voicerelay.services.MessageStore;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Search, forwarding and the preview in the list of conversations on the real server, including that none of them shows
 * or reaches a conversation the person is not part of.
 *
 * @author Angatu Sistemas
 */
class SearchForwardTest {

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("angatu.admin.password", TestClient.ADMIN_PASSWORD);
        TestClient.startServer();
    }

    private static TestClient person(String name) throws Exception {
        return TestClient.modern(name, "[]").ready();
    }

    private static String group(String id) {
        return "[{\"id\":\"" + id + "\",\"token\":\"" + "e".repeat(64) + "\"}]";
    }

    private static List<String> texts(JsonObject answer) {
        return answer.getAsJsonArray("messages").asList().stream().map(m -> m.getAsJsonObject().get("text").getAsString()).toList();
    }

    private static String forward(String id, String nonce, String... chats) {
        return "\"id\":\"" + id + "\",\"nonce\":\"" + nonce + "\",\"chats\":[\"" + String.join("\",\"", chats) + "\"]";
    }

    @Test
    void searchIgnoresCapitalsAndAccentsAndOnlyLooksWhereThePersonReads() throws Exception {
        String group = "g_00000000000000a1";
        TestClient ana = TestClient.modern("Ana", group(group)).ready();
        TestClient bia = person("Bia");
        TestClient cid = person("Cid");
        ana.say(group, "Reunião amanhã no grupo xyzzy");
        bia.say("dm:" + cid.id, "reuniao secreta xyzzy");
        ana.say("dm:" + bia.id, "REUNIÃO particular xyzzy");
        bia.say("publico", "reunião aberta xyzzy");
        String space = SpaceTest.id(SpaceTest.create(cid, "Busca"));
        String channel = SpaceTest.channel(cid.ok("space.list", "").getAsJsonArray("spaces").get(0).getAsJsonObject(), "text");
        cid.say(channel, "reunião do canal xyzzy");

        assertEquals(List.of("reunião aberta xyzzy", "REUNIÃO particular xyzzy", "Reunião amanhã no grupo xyzzy"),
                texts(ana.ok("chat.search", "\"q\":\"reuniao\"")), "newest first, and only hers");
        assertEquals(List.of("reunião do canal xyzzy", "reunião aberta xyzzy", "reuniao secreta xyzzy"),
                texts(cid.ok("chat.search", "\"q\":\"Reunião\"")));
        assertEquals(List.of("Reunião amanhã no grupo xyzzy"), texts(ana.ok("chat.search", "\"q\":\"amanha\",\"chat\":\"" + group + "\"")));
        assertEquals(List.of("REUNIÃO particular xyzzy"), texts(bia.ok("chat.search", "\"q\":\"reunião\",\"from\":\"" + ana.id + "\"")),
                "Bia is not in the group Ana wrote in");
        assertEquals("Você não participa desta conversa.", ana.refused("chat.search", "\"q\":\"xyzzy\",\"chat\":\"" + channel + "\""));
        assertEquals("Você não participa desta conversa.",
                ana.refused("chat.search", "\"q\":\"xyzzy\",\"chat\":\"dm:" + pair(bia.id, cid.id) + "\""));
        assertEquals("Você não participa desta conversa.", bia.refused("chat.search", "\"q\":\"xyzzy\",\"chat\":\"" + group + "\""));
        assertEquals("Busque com 2 a 100 caracteres.", ana.refused("chat.search", "\"q\":\"x\""));
        assertEquals("Busque com 2 a 100 caracteres.", ana.refused("chat.search", "\"q\":\"" + "x".repeat(101) + "\""));
        assertEquals("Pessoa inválida.", ana.refused("chat.search", "\"q\":\"xy\",\"from\":\"alguem\""));
        assertTrue(space.startsWith("s_"));

        // A mention travels as an id, which a search must not match.
        ana.say("publico", "oi <@" + bia.id + ">");
        assertEquals(0, ana.ok("chat.search", "\"q\":\"" + bia.id.substring(0, 8) + "\"").getAsJsonArray("messages").size());
    }

    private static String pair(String a, String b) {
        return a.compareTo(b) < 0 ? a + "+" + b : b + "+" + a;
    }

    @Test
    void searchPagesAndStopsAfterABoundedNumberOfMessages() throws Exception {
        String group = "g_00000000000000a2";
        TestClient ana = TestClient.modern("Ana", group(group)).ready();
        for (int i = 1; i <= 5; i++) {
            ana.say(group, "pagina " + i);
        }
        JsonObject first = ana.ok("chat.search", "\"q\":\"pagina\",\"limit\":2");
        assertEquals(List.of("pagina 5", "pagina 4"), texts(first));
        JsonObject second = ana.ok("chat.search", "\"q\":\"pagina\",\"limit\":2,\"before\":" + first.get("next").getAsLong());
        assertEquals(List.of("pagina 3", "pagina 2"), texts(second));
        JsonObject last = ana.ok("chat.search", "\"q\":\"pagina\",\"limit\":2,\"before\":" + second.get("next").getAsLong());
        assertEquals(List.of("pagina 1"), texts(last));
        assertEquals(0, last.get("next").getAsLong());

        TestClient bia = person("Bia");
        ana.say("publico", "agulha no fundo");
        Saveable.transaction(() -> {
            for (int i = 0; i < 20_100; i++) {
                StoredMessage filler = new StoredMessage();
                filler.setChat("publico");
                filler.setSender("a".repeat(20));
                filler.setText("palha");
                MessageStore.insert(filler);
            }
        });
        JsonObject shallow = bia.ok("chat.search", "\"q\":\"agulha\"");
        assertEquals(0, shallow.getAsJsonArray("messages").size());
        long next = shallow.get("next").getAsLong();
        assertTrue(next > 0, "stopped after 20,000 messages, saying where to carry on");
        assertEquals(List.of("agulha no fundo"), texts(bia.ok("chat.search", "\"q\":\"agulha\",\"before\":" + next)));

        for (int i = 0; i < 8; i++) {
            bia.ask("chat.search", "\"q\":\"nada\",\"chat\":\"dm:" + ana.id + "\"");
        }
        bia.ask("chat.search", "\"q\":\"nada\",\"chat\":\"dm:" + ana.id + "\"");
        assertEquals("Muitas buscas em pouco tempo. Espere alguns segundos e tente de novo.",
                bia.refused("chat.search", "\"q\":\"nada\",\"chat\":\"dm:" + ana.id + "\""));
    }

    @Test
    void forwardingCopiesTextAndFilesWhereThePersonMayWrite() throws Exception {
        TestClient ana = person("Ana");
        TestClient bia = person("Bia");
        TestClient cid = person("Cid");
        byte[] file = "relatório".getBytes(StandardCharsets.UTF_8);
        String upload = TestClient.json(ana.upload("relatorio.txt", "text/plain", file).body()).get("id").getAsString();
        JsonObject source = ana.ok("chat.send", "\"chat\":\"dm:" + bia.id + "\",\"nonce\":\"" + TestClient.nonce()
                + "\",\"text\":\"olhem <@" + cid.id + ">\",\"attachments\":[\"" + upload + "\"]").getAsJsonObject("message");
        String id = source.get("id").getAsString();
        assertFalse(source.has("forwarded"));
        assertEquals("Mensagem não encontrada.", cid.refused("chat.forward", forward(id, TestClient.nonce(), "publico")),
                "no forwarding what one cannot read");

        JsonObject view = SpaceTest.create(bia, "Destino");
        String channel = SpaceTest.channel(view, "text");
        SpaceTest.join(cid, bia, SpaceTest.id(view));
        String nonce = TestClient.nonce();
        cid.frames.clear();
        JsonArray sent = bia.ok("chat.forward", forward(id, nonce, "publico", channel, "dm:" + cid.id)).getAsJsonArray("messages");
        assertEquals(3, sent.size());
        JsonObject inChannel = sent.get(1).getAsJsonObject();
        assertEquals(channel, inChannel.get("chat").getAsString());
        assertTrue(inChannel.get("forwarded").getAsBoolean());
        assertEquals(bia.id, inChannel.get("from").getAsString());
        assertEquals("olhem <@" + cid.id + ">", inChannel.get("text").getAsString());
        assertEquals(0, inChannel.getAsJsonArray("mentions").size(), "forwarding mentions nobody again");
        JsonObject copy = inChannel.getAsJsonArray("attachments").get(0).getAsJsonObject();
        String copyId = copy.get("id").getAsString();
        assertNotEquals(upload, copyId);
        assertEquals("relatorio.txt", copy.get("name").getAsString());
        assertArrayEquals(file, cid.get("/api/files/" + copyId).body());
        assertEquals(404, cid.get("/api/files/" + upload).statusCode(), "the original stays private");
        cid.await("chat.new", e -> e.getAsJsonObject("message").get("chat").getAsString().equals(channel));

        JsonArray again = bia.ok("chat.forward", forward(id, nonce, "publico", channel, "dm:" + cid.id)).getAsJsonArray("messages");
        assertEquals(inChannel.get("id"), again.get(1).getAsJsonObject().get("id"), "asking again creates nothing");
        assertEquals(1, bia.ok("chat.history", "\"chat\":\"" + channel + "\"").getAsJsonArray("messages").size());

        ana.ok("chat.delete", "\"id\":\"" + id + "\"");
        assertFalse(Files.exists(AttachmentStore.path(upload)));
        assertArrayEquals(file, cid.get("/api/files/" + copyId).body(), "the copy outlives the original");
    }

    @Test
    void forwardingIsAllOrNothingAndBounded() throws Exception {
        TestClient ana = person("Ana");
        TestClient bia = person("Bia");
        JsonObject view = SpaceTest.create(bia, "Somente leitura");
        String space = SpaceTest.id(view);
        String channel = SpaceTest.channel(view, "text");
        SpaceTest.join(ana, bia, space);
        bia.ok("channel.update", "\"space\":\"" + space + "\",\"channel\":\"" + channel + "\",\"readOnly\":true");
        String id = ana.say("dm:" + bia.id, "repassar").get("id").getAsString();
        long before = MessageStore.count();
        assertEquals("Este canal é só de leitura.", ana.refused("chat.forward", forward(id, TestClient.nonce(), "publico", channel)));
        assertEquals("Você não participa desta conversa.",
                ana.refused("chat.forward", forward(id, TestClient.nonce(), "publico", "c_00000000000000ff")));
        assertEquals("Você não participa desta conversa.",
                ana.refused("chat.forward", forward(id, TestClient.nonce(), "g_00000000000000ff")));
        assertEquals(before, MessageStore.count(), "nothing was written anywhere");
        assertEquals("Escolha de 1 a 5 conversas para encaminhar.", ana.refused("chat.forward",
                "\"id\":\"" + id + "\",\"nonce\":\"n1\",\"chats\":[]"));
        assertEquals("Escolha de 1 a 5 conversas para encaminhar.", ana.refused("chat.forward",
                forward(id, "n2", "publico", "dm:" + "1".repeat(20), "dm:" + "2".repeat(20), "dm:" + "3".repeat(20),
                        "dm:" + "4".repeat(20), "dm:" + "5".repeat(20))));

        // Each destination counts as a message sent: ten in ten seconds.
        String[] five = {"publico", "dm:" + "1".repeat(20), "dm:" + "2".repeat(20), "dm:" + "3".repeat(20), "dm:" + "4".repeat(20)};
        ana.ok("chat.forward", forward(id, TestClient.nonce(), five));
        assertEquals("Você está enviando mensagens rápido demais. Espere alguns segundos.",
                ana.refused("chat.forward", forward(id, TestClient.nonce(), five)));

        String upload = TestClient.json(bia.upload("some.txt", "text/plain", "x".getBytes()).body()).get("id").getAsString();
        JsonObject withFile = bia.ok("chat.send", "\"chat\":\"publico\",\"nonce\":\"" + TestClient.nonce()
                + "\",\"text\":\"\",\"attachments\":[\"" + upload + "\"]").getAsJsonObject("message");
        MessageStore.update(withFile.get("id").getAsString(),
                stored -> stored.setAttachments(stored.getAttachments().stream().map(StoredMessage.AttachmentRef::asExpired).toList()));
        long files = Saveable.count(Attachment.class);
        assertEquals("Não há o que encaminhar: os anexos desta mensagem expiraram.",
                bia.refused("chat.forward", forward(withFile.get("id").getAsString(), TestClient.nonce(), "publico")));
        assertEquals(files, Saveable.count(Attachment.class));
    }

    @Test
    void theListOfConversationsShowsTheLastMessageOfEach() throws Exception {
        String group = "g_00000000000000a3";
        TestClient ana = TestClient.modern("Ana", group(group)).ready();
        TestClient bia = TestClient.modern("Bia", group(group)).ready();
        JsonObject view = SpaceTest.create(ana, "Prévias");
        SpaceTest.join(bia, ana, SpaceTest.id(view));
        String channel = SpaceTest.channel(view, "text");
        String voice = SpaceTest.channel(view, "voice");
        ana.say(group, "primeira do grupo");
        ana.say(group, "a".repeat(70) + " <@" + bia.id + "> fim");
        ana.say(channel, "no canal <@" + bia.id + ">");
        String upload = TestClient.json(ana.upload("v.txt", "text/plain", "x".getBytes()).body()).get("id").getAsString();
        JsonObject direct = ana.ok("chat.send", "\"chat\":\"dm:" + bia.id + "\",\"nonce\":\"" + TestClient.nonce()
                + "\",\"text\":\"\",\"attachments\":[\"" + upload + "\"]").getAsJsonObject("message");

        JsonObject chats = bia.ok("chat.unread", "").getAsJsonObject("chats");
        JsonObject last = chats.getAsJsonObject(group).getAsJsonObject("last");
        assertEquals(ana.id, last.get("from").getAsString());
        assertEquals("Ana", last.get("name").getAsString());
        assertEquals("a".repeat(70) + " ", last.get("text").getAsString(), "a mention is never cut in half");
        assertEquals(2, chats.getAsJsonObject(group).get("count").getAsInt());
        assertEquals(1, chats.getAsJsonObject(group).get("mentions").getAsInt());
        assertEquals(1, chats.getAsJsonObject(channel).get("count").getAsInt());
        assertEquals(1, chats.getAsJsonObject(channel).get("mentions").getAsInt());
        assertEquals("no canal <@" + bia.id + ">", chats.getAsJsonObject(channel).getAsJsonObject("last").get("text").getAsString());
        JsonObject empty = chats.getAsJsonObject(voice);
        assertEquals(0, empty.get("lastSeq").getAsLong());
        assertFalse(empty.has("last"));
        JsonObject privateChat = chats.getAsJsonObject(direct.get("chat").getAsString());
        assertEquals(1, privateChat.getAsJsonObject("last").get("attachments").getAsInt());
        assertEquals(direct.get("ts"), privateChat.getAsJsonObject("last").get("ts"));
        assertEquals(direct.get("seq"), privateChat.get("lastSeq"));
        // The messages count as delivered to whoever just caught up.
        for (JsonElement receipt : ana.await("chat.receipts", e -> e.toString().contains(bia.id)).getAsJsonArray("receipts")) {
            assertTrue(receipt.getAsJsonObject().get("d").getAsLong() > 0);
        }
    }

    @Test
    void theListStaysCompleteWithManyConversations() throws Exception {
        TestClient owner = person("Muitas");
        for (int i = 0; i < 10; i++) {
            SpaceTest.create(owner, "Servidor " + i);
        }
        List<String> channels = owner.ok("space.list", "").getAsJsonArray("spaces").asList().stream()
                .map(space -> SpaceTest.channel(space.getAsJsonObject(), "text")).toList();
        Saveable.transaction(() -> {
            for (int i = 0; i < 450; i++) {
                StoredMessage message = new StoredMessage();
                message.setChat("dm:" + pair(owner.id, String.format("%020x", i)));
                message.setSender(String.format("%020x", i));
                message.setRecipient(owner.id);
                message.setText("conversa " + i);
                MessageStore.insert(message);
            }
        });
        owner.say(channels.getLast(), "no último");
        JsonObject chats = owner.ok("chat.unread", "").getAsJsonObject("chats");
        assertTrue(chats.size() >= 471, "public, twenty channels and every private chat: " + chats.size());
        assertEquals("no último", chats.getAsJsonObject(channels.getLast()).getAsJsonObject("last").get("text").getAsString());
    }
}
