package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Media;
import br.com.angatusistemas.voicerelay.services.MediaStore;
import br.com.angatusistemas.voicerelay.utils.ProfileImage;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Profiles, statuses and pictures on the real server: what each person publishes, that someone invisible is never told
 * apart from someone gone, and that only real, bounded WebP and GIF files are kept, for whoever uploaded them.
 *
 * @author Angatu Sistemas
 */
class ProfileTest {

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("angatu.admin.password", TestClient.ADMIN_PASSWORD);
        TestClient.startServer();
    }

    private static TestClient person(String name) throws Exception {
        return TestClient.modern(name, "[]").ready();
    }

    private static String upload(TestClient who, String kind, byte[] body) throws Exception {
        HttpResponse<byte[]> response = who.picture(kind, body);
        assertEquals(201, response.statusCode(), new String(response.body(), StandardCharsets.UTF_8));
        return TestClient.json(response.body()).get("id").getAsString();
    }

    private static JsonObject profile(TestClient asking, String person) throws InterruptedException {
        return asking.ok("profile.get", "\"id\":\"" + person + "\"").getAsJsonObject("profile");
    }

    private static boolean about(JsonObject frame, String person) {
        return frame.toString().contains(person);
    }

    @Test
    void aProfileIsBornOnConnectingAndSharedWhenChanged() throws Exception {
        TestClient watcher = person("Vigia");
        TestClient ana = person("Ana");
        JsonObject own = ana.welcome.getAsJsonObject("profile");
        assertEquals("online", own.get("status").getAsString());
        assertEquals("", own.get("bio").getAsString());
        assertTrue(own.get("firstSeen").getAsLong() > 0);

        watcher.frames.clear();
        JsonObject saved = ana.ok("profile.set", "\"bio\":\"gosto de gatos\",\"statusText\":\"na biblioteca\",\"status\":\"dnd\","
                + "\"accent\":\"#A1B2C3\"").getAsJsonObject("profile");
        assertEquals("#a1b2c3", saved.get("accent").getAsString());
        JsonObject update = watcher.next("profile.update").getAsJsonObject("profile");
        assertEquals(ana.id, update.get("id").getAsString());
        assertEquals("dnd", update.get("status").getAsString());
        assertEquals("gosto de gatos", update.get("bio").getAsString());
        JsonObject read = profile(watcher, ana.id);
        assertEquals("na biblioteca", read.get("statusText").getAsString());
        TestClient later = person("Depois");
        JsonObject peer = later.welcome.getAsJsonArray("peers").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(p -> p.get("id").getAsString().equals(ana.id)).findFirst().orElseThrow();
        assertEquals("dnd", peer.get("status").getAsString());
        assertEquals("na biblioteca", peer.get("statusText").getAsString());
        assertEquals("#a1b2c3", peer.get("accent").getAsString());
        assertEquals(read.get("updatedAt").getAsLong(), peer.get("profileAt").getAsLong());

        ana.send("{\"t\":\"name\",\"name\":\"Ana Clara\"}");
        watcher.await("peer", e -> e.getAsJsonObject("peer").get("name").getAsString().equals("Ana Clara"));
        assertEquals("Ana Clara", profile(watcher, ana.id).get("name").getAsString());

        JsonArray many = watcher.ok("profile.many", "\"ids\":[\"" + ana.id + "\",\"" + watcher.id + "\",\"" + "0".repeat(20) + "\",\"x\"]")
                .getAsJsonArray("profiles");
        assertEquals(2, many.size());
        assertEquals("Peça no máximo 100 perfis de cada vez.", watcher.refused("profile.many", "\"ids\":[" + ids(101) + "]"));
        assertEquals("Perfil não encontrado.", watcher.refused("profile.get", "\"id\":\"nada\""));
        assertEquals("O texto sobre você pode ter até 190 caracteres.", ana.refused("profile.set", "\"bio\":\"" + "b".repeat(191) + "\""));
        assertEquals("A frase de status pode ter até 128 caracteres.",
                ana.refused("profile.set", "\"statusText\":\"" + "s".repeat(129) + "\""));
        assertEquals("Status inválido.", ana.refused("profile.set", "\"status\":\"offline\""));
        assertEquals("Escolha uma cor no formato #rrggbb.", ana.refused("profile.set", "\"accent\":\"azul\""));
    }

    private static String ids(int count) {
        StringBuilder ids = new StringBuilder();
        for (int i = 0; i < count; i++) {
            ids.append(i == 0 ? "" : ",").append('"').append(String.format("%020x", i)).append('"');
        }
        return ids.toString();
    }

    @Test
    void someoneInvisibleLooksExactlyLikeSomeoneGone() throws Exception {
        TestClient watcher = person("Vigia");
        TestClient ghost = person("Fantasma");
        watcher.admin();
        String space = SpaceTest.id(SpaceTest.create(watcher, "Sombras"));
        JsonObject view = SpaceTest.join(ghost, watcher, space);
        String text = SpaceTest.channel(view, "text");
        watcher.next("online");
        Thread.sleep(300);
        watcher.frames.clear();

        ghost.ok("profile.set", "\"status\":\"invisible\"");
        assertEquals(ghost.id, watcher.next("offline").get("id").getAsString());
        long seen = profile(watcher, ghost.id).get("lastSeen").getAsLong();
        assertEquals("offline", profile(watcher, ghost.id).get("status").getAsString());
        assertEquals("invisible", profile(ghost, ghost.id).get("status").getAsString(), "to themselves it stays what they chose");

        // Nothing they do on their own reaches anyone else.
        watcher.frames.clear();
        Thread.sleep(20);
        TestClient desk = ghost.secondDevice().connect("Fantasma", "[]", true, true).ready();
        assertEquals("invisible", desk.welcome.getAsJsonObject("profile").get("status").getAsString());
        desk.send("{\"t\":\"name\",\"name\":\"Outro nome\"}");
        desk.send("{\"t\":\"groups\",\"groups\":[]}");
        desk.ok("profile.set", "\"bio\":\"escondido\",\"statusText\":\"xiu\"");
        desk.send("{\"t\":\"route\",\"to\":\"*\",\"f\":{\"t\":\"rtt\",\"ms\":20}}");
        desk.send("{\"t\":\"route\",\"to\":\"" + watcher.id + "\",\"f\":{\"t\":\"profile?\"}}");
        desk.send("{\"t\":\"chat.typing\",\"chat\":\"dm:" + watcher.id + "\"}");
        desk.send("{\"t\":\"chat.typing\",\"chat\":\"" + text + "\"}");
        Thread.sleep(500);
        assertTrue(watcher.frames.stream().noneMatch(f -> about(f, ghost.id)), watcher.frames.toString());
        TestClient newcomer = person("Novato");
        assertFalse(newcomer.welcome.getAsJsonArray("peers").toString().contains(ghost.id));
        assertEquals(seen, profile(watcher, ghost.id).get("lastSeen").getAsLong(), "being here does not move 'last seen'");
        for (JsonElement m : watcher.ok("space.members", "\"space\":\"" + space + "\"").getAsJsonArray("members")) {
            JsonObject member = m.getAsJsonObject();
            assertEquals(member.get("id").getAsString().equals(watcher.id), member.get("online").getAsBoolean());
        }
        assertTrue(ghost.ok("space.members", "\"space\":\"" + space + "\"").toString().contains("\"online\":true"));
        for (JsonElement p : watcher.ok("admin.people", "\"q\":\"Outro\"").getAsJsonArray("people")) {
            assertFalse(p.getAsJsonObject().get("online").getAsBoolean());
        }

        // Messages still arrive, but nothing says they did until they are read.
        watcher.frames.clear();
        ghost.frames.clear();
        long seq = watcher.say("dm:" + ghost.id, "está aí?").get("seq").getAsLong();
        ghost.next("chat.new");
        ghost.ok("chat.unread", "");
        assertFalse(watcher.received("chat.receipts", 500), "no delivered tick for someone hidden");
        assertFalse(watcher.frames.stream().anyMatch(f -> f.get("t").getAsString().equals("online")));

        // Leaving while hidden is silent too, and coming back into view is an arrival.
        ghost.send("{\"t\":\"bye\"}");
        desk.send("{\"t\":\"bye\"}");
        assertFalse(watcher.received("offline", 500));
        TestClient back = new TestClient(ghost.keys, ghost.device).connect("Fantasma", "[]", true, true).ready();
        watcher.frames.clear();
        back.ok("chat.read", "\"chat\":\"dm:" + watcher.id + "\",\"seq\":" + seq);
        watcher.next("chat.receipts");
        back.ok("profile.set", "\"status\":\"online\"");
        assertEquals(ghost.id, watcher.next("online").getAsJsonObject("peer").get("id").getAsString());
        assertEquals("online", watcher.await("profile.update", e -> about(e, ghost.id)).getAsJsonObject("profile").get("status").getAsString());
        assertTrue(profile(watcher, ghost.id).get("lastSeen").getAsLong() > seen);
        back.send("{\"t\":\"bye\"}");
        assertEquals(ghost.id, watcher.next("offline").get("id").getAsString());
        assertEquals("offline", profile(watcher, ghost.id).get("status").getAsString());
    }

    @Test
    void picturesAreCheckedByTheirBytesAndBoundedInSize() throws Exception {
        TestClient ana = person("Ana");
        HttpResponse<byte[]> still = ana.picture("avatar", Pictures.webp(128, 128));
        assertEquals(201, still.statusCode(), new String(still.body(), StandardCharsets.UTF_8));
        JsonObject ref = TestClient.json(still.body());
        assertEquals("image/webp", ref.get("type").getAsString());
        assertEquals(128, ref.get("width").getAsInt());
        assertEquals(128, ref.get("height").getAsInt());
        assertFalse(ref.get("animated").getAsBoolean());
        JsonObject moving = TestClient.json(ana.picture("icon", Pictures.gif(64, 32, 3)).body());
        assertEquals("image/gif", moving.get("type").getAsString());
        assertEquals(32, moving.get("height").getAsInt());
        assertTrue(moving.get("animated").getAsBoolean());
        JsonObject animated = TestClient.json(ana.picture("banner", Pictures.animatedWebp(1920, 1080)).body());
        assertTrue(animated.get("animated").getAsBoolean());
        assertEquals(1920, animated.get("width").getAsInt());

        byte[] png = new byte[100];
        png[0] = (byte) 0x89;
        png[1] = 'P';
        png[2] = 'N';
        png[3] = 'G';
        assertEquals(415, ana.picture("avatar", png).statusCode());
        assertEquals(415, ana.picture("avatar", "<svg xmlns=\"x\"></svg>".getBytes(StandardCharsets.UTF_8)).statusCode());
        assertEquals(415, ana.picture("avatar", new byte[0]).statusCode());
        assertEquals(415, ana.picture("avatar", Arrays.copyOf(Pictures.webp(10, 10), 20)).statusCode(), "cut short");
        assertEquals(400, ana.picture("avatar", Pictures.webp(513, 10)).statusCode());
        assertEquals(400, ana.picture("icon", Pictures.gif(10, 600, 1)).statusCode());
        assertEquals(400, ana.picture("banner", Pictures.webp(1921, 100)).statusCode());
        assertEquals(413, ana.picture("avatar", Pictures.webp(10, 10, 1024 * 1024)).statusCode());
        assertEquals(201, ana.picture("banner", Pictures.webp(100, 100, 2 * 1024 * 1024)).statusCode());
        assertEquals(413, ana.picture("banner", Pictures.webp(100, 100, 3 * 1024 * 1024)).statusCode());
        assertEquals(400, ana.picture("wallpaper", Pictures.webp(10, 10)).statusCode());
        HttpResponse<byte[]> anonymous = TestClient.HTTP.send(HttpRequest.newBuilder(URI.create("http://" + TestClient.base + "/api/media"))
                .header("X-AV-Kind", "avatar").POST(HttpRequest.BodyPublishers.ofByteArray(Pictures.webp(8, 8))).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(401, anonymous.statusCode());
    }

    @Test
    void aPictureServesOnlyItsOwnerAndGoesWhenReplaced() throws Exception {
        TestClient ana = person("Ana");
        TestClient bia = person("Bia");
        byte[] first = Pictures.gif(100, 100, 2);
        String avatar = upload(ana, "avatar", first);
        String unavailable = "Essa imagem não está disponível. Envie o arquivo de novo.";
        assertEquals(unavailable, bia.refused("profile.set", "\"avatar\":\"" + avatar + "\""), "someone else's");
        assertEquals(unavailable, ana.refused("profile.set", "\"banner\":\"" + avatar + "\""), "the wrong kind");
        assertEquals(unavailable, ana.refused("profile.set", "\"avatar\":\"../../database.db\""));
        assertEquals(avatar, ana.ok("profile.set", "\"avatar\":\"" + avatar + "\"").getAsJsonObject("profile").get("avatar").getAsString());
        ana.ok("profile.set", "\"avatar\":\"" + avatar + "\"");
        HttpResponse<byte[]> seen = bia.get("/api/media/" + avatar);
        assertEquals(200, seen.statusCode());
        assertArrayEquals(first, seen.body());
        assertEquals("image/gif", seen.headers().firstValue("Content-Type").orElse(""));
        assertEquals("nosniff", seen.headers().firstValue("X-Content-Type-Options").orElse(""));
        assertEquals(404, bia.get("/api/media/" + "f".repeat(32)).statusCode());
        assertEquals(401, TestClient.HTTP.send(HttpRequest.newBuilder(URI.create("http://" + TestClient.base + "/api/media/" + avatar)).GET()
                .build(), HttpResponse.BodyHandlers.ofByteArray()).statusCode());

        // The same picture is used once: not by a space as well.
        String space = SpaceTest.id(SpaceTest.create(ana, "Fotos"));
        String icon = upload(ana, "icon", Pictures.webp(64, 64));
        ana.ok("space.media", "\"space\":\"" + space + "\",\"kind\":\"icon\",\"media\":\"" + icon + "\"");
        assertEquals(unavailable, ana.refused("space.media", "\"space\":\"" + space + "\",\"kind\":\"banner\",\"media\":\"" + icon + "\""));
        SpaceTest.join(bia, ana, space);
        String stolen = upload(bia, "icon", Pictures.webp(64, 64));
        assertEquals("Você não tem permissão para isso.",
                bia.refused("space.media", "\"space\":\"" + space + "\",\"kind\":\"icon\",\"media\":\"" + stolen + "\""));
        assertEquals(unavailable, ana.refused("space.media", "\"space\":\"" + space + "\",\"kind\":\"icon\",\"media\":\"" + stolen + "\""));

        String second = upload(ana, "avatar", Pictures.webp(50, 50));
        ana.ok("profile.set", "\"avatar\":\"" + second + "\"");
        assertEquals(404, bia.get("/api/media/" + avatar).statusCode());
        assertFalse(Files.exists(MediaStore.path(avatar)));
        ana.ok("profile.set", "\"avatar\":\"\"");
        assertFalse(Files.exists(MediaStore.path(second)));
        ana.ok("space.delete", "\"space\":\"" + space + "\",\"confirm\":\"Fotos\"");
        assertFalse(Files.exists(MediaStore.path(icon)));
        assertFalse(Saveable.exists(Media.class, icon));
    }

    @Test
    void unusedPicturesGoUploadsAreLimitedAndTheCeilingHolds() throws Exception {
        TestClient ana = person("Ana");
        String used = upload(ana, "avatar", Pictures.webp(20, 20));
        ana.ok("profile.set", "\"avatar\":\"" + used + "\"");
        String forgotten = upload(ana, "avatar", Pictures.webp(20, 20));
        String recent = upload(ana, "avatar", Pictures.webp(20, 20));
        Saveable.mutate(Media.class, forgotten, media -> media.setCreatedAt(1));
        Saveable.mutate(Media.class, used, media -> media.setCreatedAt(1));
        long before = MediaStore.bytes();
        assertEquals(1, MediaStore.sweepUnused());
        assertFalse(Files.exists(MediaStore.path(forgotten)));
        assertTrue(Files.exists(MediaStore.path(used)) && Files.exists(MediaStore.path(recent)));
        assertTrue(MediaStore.bytes() < before);

        TestClient keen = person("Insistente");
        String oldest = upload(keen, "icon", Pictures.webp(8, 8));
        for (int i = 0; i < 19; i++) {
            upload(keen, "icon", Pictures.webp(8, 8));
        }
        assertFalse(Saveable.exists(Media.class, oldest), "only the newest unused ones are kept");
        assertEquals(429, keen.picture("icon", Pictures.webp(8, 8)).statusCode(), "20 every 10 minutes");

        System.setProperty("angatu.media.limit", Long.toString(MediaStore.bytes() + 1000));
        try {
            HttpResponse<byte[]> full = ana.picture("avatar", Pictures.webp(20, 20, 2000));
            assertEquals(507, full.statusCode());
            assertTrue(new String(full.body(), StandardCharsets.UTF_8).contains("O espaço de fotos e GIFs do servidor está cheio."));
        } finally {
            System.clearProperty("angatu.media.limit");
        }
    }

    @Test
    void damagedImagesAreRejectedWithoutFailing() throws Exception {
        Path file = Files.createTempFile("picture", ".bin");
        Random random = new Random(7);
        for (byte[] valid : new byte[][] {Pictures.gif(40, 30, 3), Pictures.webp(40, 30, 50), Pictures.animatedWebp(40, 30)}) {
            Files.write(file, valid);
            assertEquals(40, ProfileImage.inspect(file).orElseThrow().width());
            for (int length = 0; length < valid.length - 1; length++) {
                Files.write(file, Arrays.copyOf(valid, length));
                Optional<ProfileImage.Image> cut = ProfileImage.inspect(file);
                // A GIF without its trailer still shows the frames it has; a WebP cut short never passes.
                assertTrue(cut.isEmpty() || cut.get().type().equals("image/gif"), "length " + length);
            }
            for (int round = 0; round < 400; round++) {
                byte[] damaged = valid.clone();
                for (int i = 0; i < 4; i++) {
                    damaged[random.nextInt(damaged.length)] = (byte) random.nextInt(256);
                }
                Files.write(file, damaged);
                ProfileImage.inspect(file);
            }
        }
        Files.delete(file);
    }
}
