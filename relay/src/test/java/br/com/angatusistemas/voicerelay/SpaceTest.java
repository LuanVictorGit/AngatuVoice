package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Attachment;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.services.AttachmentStore;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Spaces on the real server: creating and joining, channels, roles and their hierarchy, moderation, what a channel lets
 * each member do, and that nobody outside a space reaches anything in it.
 *
 * @author Angatu Sistemas
 */
class SpaceTest {

    private static final String OUTRANKED = "Você só pode agir sobre quem tem um cargo abaixo do seu.";
    private static final String ROLE_ABOVE = "Você só pode mexer em cargos abaixo do seu cargo mais alto.";
    private static final String NOT_HELD = "Você não pode dar nem tirar uma permissão que você não tem.";
    private static final String NO_PERMISSION = "Você não tem permissão para isso.";
    private static final String NOT_IN_CHAT = "Você não participa desta conversa.";

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("angatu.admin.password", TestClient.ADMIN_PASSWORD);
        TestClient.startServer();
    }

    private static TestClient person(String name) throws Exception {
        return TestClient.modern(name, "[]").ready();
    }

    static JsonObject create(TestClient owner, String name) throws InterruptedException {
        return owner.ok("space.create", "\"name\":\"" + name + "\"").getAsJsonObject("space");
    }

    static String id(JsonObject view) {
        return view.get("id").getAsString();
    }

    static String invite(TestClient member, String space) throws InterruptedException {
        return member.ok("space.invite", "\"space\":\"" + space + "\"").get("invite").getAsString();
    }

    static JsonObject join(TestClient who, TestClient inviter, String space) throws InterruptedException {
        return who.ok("space.join", "\"invite\":\"" + invite(inviter, space) + "\"").getAsJsonObject("space");
    }

    static String channel(JsonObject view, String type) {
        for (JsonElement c : view.getAsJsonArray("channels")) {
            if (type.equals(c.getAsJsonObject().get("type").getAsString())) {
                return c.getAsJsonObject().get("id").getAsString();
            }
        }
        throw new AssertionError("no " + type + " channel in " + view);
    }

    private static String role(TestClient actor, String space, String name, int permissions) throws InterruptedException {
        JsonObject view = actor.ok("role.create", "\"space\":\"" + space + "\",\"name\":\"" + name + "\",\"color\":\"#AA00FF\","
                + "\"permissions\":" + permissions).getAsJsonObject("space");
        for (JsonElement r : view.getAsJsonArray("roles")) {
            if (name.equals(r.getAsJsonObject().get("name").getAsString())) {
                return r.getAsJsonObject().get("id").getAsString();
            }
        }
        throw new AssertionError("role not created: " + view);
    }

    private static void give(TestClient actor, String space, String person, String... roles) throws InterruptedException {
        actor.ok("member.roles", rolesFields(space, person, roles));
    }

    private static String rolesFields(String space, String person, String... roles) {
        String list = roles.length == 0 ? "" : "\"" + String.join("\",\"", roles) + "\"";
        return on(space, person) + ",\"roles\":[" + list + "]";
    }

    private static String on(String space, String person) {
        return "\"space\":\"" + space + "\",\"person\":\"" + person + "\"";
    }

    private static String in(String space) {
        return "\"space\":\"" + space + "\"";
    }

    private static String message(String chat, String text) {
        return "\"chat\":\"" + chat + "\",\"nonce\":\"" + TestClient.nonce() + "\",\"text\":\"" + text + "\"";
    }

    private static String history(String chat) {
        return "\"chat\":\"" + chat + "\"";
    }

    @Test
    void aSpaceIsBornWithTwoChannelsAndEveryDeviceKnowsIt() throws Exception {
        TestClient owner = person("Dona");
        TestClient desk = owner.secondDevice().connect("Dona", "[]", true, true).ready();
        JsonObject view = create(owner, "  Clube da Leitura  ");
        assertTrue(id(view).matches("s_[0-9a-f]{16}"));
        assertEquals("Clube da Leitura", view.get("name").getAsString());
        assertEquals(owner.id, view.get("owner").getAsString());
        assertEquals(Permissions.DEFAULT, view.get("defaultPermissions").getAsInt());
        assertEquals(1, view.get("memberCount").getAsInt());
        assertEquals(Permissions.ALL, view.getAsJsonObject("me").get("permissions").getAsInt());
        assertFalse(view.has("invite"), "the invite is asked for on its own");
        JsonArray channels = view.getAsJsonArray("channels");
        assertEquals("geral", channels.get(0).getAsJsonObject().get("name").getAsString());
        assertEquals("text", channels.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("Voz", channels.get(1).getAsJsonObject().get("name").getAsString());
        assertEquals("voice", channels.get(1).getAsJsonObject().get("type").getAsString());
        assertEquals(id(view), desk.next("space.update").getAsJsonObject("space").get("id").getAsString());
        assertTrue(invite(owner, id(view)).length() >= 20);
        assertEquals(1, owner.ok("space.list", "").getAsJsonArray("spaces").size());
        TestClient back = new TestClient(owner.keys, "0000000000000abc").connect("Dona", "[]", true, true).ready();
        assertEquals(id(view), id(back.welcome.getAsJsonArray("spaces").get(0).getAsJsonObject()));
        assertTrue(back.welcome.getAsJsonObject("server").has("motd"));
        assertEquals("Dê um nome ao servidor, com até 40 caracteres.", owner.refused("space.create", "\"name\":\"" + "x".repeat(41) + "\""));
        assertEquals("Dê um nome ao servidor, com até 40 caracteres.", owner.refused("space.create", "\"name\":\"   \""));
        assertEquals("A descrição pode ter até 300 caracteres.",
                owner.refused("space.create", "\"name\":\"x\",\"description\":\"" + "d".repeat(301) + "\""));
        assertEquals("Este pedido não existe.", owner.refused("space.nothing", ""));
    }

    @Test
    void invitesBringPeopleInAndLeavingTakesThemOut() throws Exception {
        TestClient owner = person("Dona");
        TestClient guest = person("Visita");
        TestClient stranger = person("Estranho");
        JsonObject view = create(owner, "Portas");
        String space = id(view);
        String text = channel(view, "text");
        owner.say(text, "antes de voce chegar");
        String invite = invite(owner, space);

        assertEquals("Convite inválido ou expirado.", guest.refused("space.preview", "\"invite\":\"nada\""));
        assertEquals("Convite inválido ou expirado.", guest.refused("space.join", "\"invite\":\"" + "A".repeat(24) + "\""));
        JsonObject preview = guest.ok("space.preview", "\"invite\":\"" + invite + "\"").getAsJsonObject("preview");
        assertEquals("Portas", preview.get("name").getAsString());
        assertEquals(1, preview.get("memberCount").getAsInt());
        assertFalse(preview.get("member").getAsBoolean());
        assertFalse(preview.has("channels"), "a preview shows nothing inside");
        assertFalse(preview.has("owner"));
        assertEquals(NOT_IN_CHAT, guest.refused("chat.history", history(text)));
        assertEquals("Você não participa deste servidor.", guest.refused("space.invite", in(space)));

        JsonObject joined = guest.ok("space.join", "\"invite\":\"" + invite + "\"").getAsJsonObject("space");
        assertEquals(2, joined.get("memberCount").getAsInt());
        assertEquals(Permissions.DEFAULT, joined.getAsJsonObject("me").get("permissions").getAsInt());
        owner.await("space.members", e -> e.get("space").getAsString().equals(space));
        JsonObject peer = owner.await("peer", e -> e.getAsJsonObject("peer").get("id").getAsString().equals(guest.id)
                && !e.getAsJsonObject("peer").getAsJsonArray("spaces").isEmpty()).getAsJsonObject("peer");
        assertEquals(space, peer.getAsJsonArray("spaces").get(0).getAsString());
        assertFalse(peer.getAsJsonArray("groups").toString().contains("c_"), "channels never go in the group list old apps read");
        assertEquals(1, guest.ok("chat.history", history(text)).getAsJsonArray("messages").size());
        guest.ok("space.join", "\"invite\":\"" + invite + "\"");
        assertEquals(2, owner.ok("space.members", in(space)).getAsJsonArray("members").size(), "joining twice is once");
        assertEquals("Você não participa deste servidor.", stranger.refused("space.members", in(space)));
        TestClient late = person("Tarde");
        assertTrue(late.welcome.getAsJsonArray("peers").asList().stream().noneMatch(p -> p.toString().contains(space)),
                "only shared spaces are told");

        assertEquals("O dono não pode sair do servidor. Transfira o servidor a outra pessoa ou apague-o.",
                owner.refused("space.leave", in(space)));
        guest.ok("space.leave", in(space));
        assertEquals("left", guest.next("space.remove").get("reason").getAsString());
        assertEquals(NOT_IN_CHAT, guest.refused("chat.history", history(text)));
        assertEquals(NOT_IN_CHAT, guest.refused("chat.send", message(text, "ainda aqui?")));
        guest.frames.clear();
        owner.say(text, "depois que saiu");
        assertFalse(guest.received("chat.new", 300));

        String old = invite(owner, space);
        owner.ok("space.invite.reset", in(space));
        assertEquals("Convite inválido ou expirado.", guest.refused("space.join", "\"invite\":\"" + old + "\""));
        join(guest, owner, space);
        assertEquals(NO_PERMISSION, guest.refused("space.invite.reset", in(space)));
        owner.ok("space.update", in(space) + ",\"defaultPermissions\":" + Permissions.SEND);
        assertEquals(NO_PERMISSION, guest.refused("space.invite", in(space)));
    }

    @Test
    void channelsAreNeverOpenedByAGroupTokenOrAnOldFrame() throws Exception {
        TestClient owner = person("Dona");
        JsonObject view = create(owner, "Fechado");
        String text = channel(view, "text");
        String forged = "[{\"id\":\"" + text + "\",\"token\":\"" + "d".repeat(64) + "\"}]";
        TestClient intruder = TestClient.modern("Intruso", forged).ready();
        assertEquals(NOT_IN_CHAT, intruder.refused("chat.history", history(text)));
        intruder.send("{\"t\":\"groups\",\"groups\":" + forged + "}");
        assertEquals(NOT_IN_CHAT, intruder.refused("chat.send", message(text, "oi")));
        owner.say(text, "segredo");
        assertFalse(intruder.received("chat.new", 300));
        assertFalse(intruder.ok("chat.unread", "").getAsJsonObject("chats").has(text));

        // An old app of a member may not write to a channel with the old frame, which skips every permission.
        TestClient oldDevice = owner.secondDevice().connect("Dona", "[]", true, false).ready();
        oldDevice.send("{\"t\":\"msg\",\"f\":{\"t\":\"msg\",\"id\":\"" + owner.id + ":antigo\",\"chat\":\"" + text + "\",\"from\":\""
                + owner.id + "\",\"ts\":1,\"text\":\"pelo caminho antigo\"}}");
        assertFalse(oldDevice.received("stored", 400));
        assertEquals(1, owner.ok("chat.history", history(text)).getAsJsonArray("messages").size());
    }

    @Test
    void sendingNeedsThePermissionAndReadOnlyAndSilenceAreHonoured() throws Exception {
        TestClient owner = person("Dona");
        TestClient member = person("Membro");
        JsonObject view = create(owner, "Regras");
        String space = id(view);
        String text = channel(view, "text");
        String voice = channel(view, "voice");
        join(member, owner, space);
        String mine = member.say(text, "posso falar").get("id").getAsString();
        member.say(voice, "o canal de voz também tem chat");

        owner.ok("channel.update", in(space) + ",\"channel\":\"" + text + "\",\"readOnly\":true");
        assertEquals("Este canal é só de leitura.", member.refused("chat.send", message(text, "e agora")));
        assertEquals("Este canal é só de leitura.", member.refused("chat.edit", "\"id\":\"" + mine + "\",\"text\":\"mudado\""));
        member.frames.clear();
        member.send("{\"t\":\"chat.typing\",\"chat\":\"" + text + "\"}");
        assertFalse(owner.received("chat.typing", 300), "who cannot write does not show as typing");
        member.ok("chat.react", "\"id\":\"" + mine + "\",\"emoji\":\"👍\",\"on\":true");
        owner.say(text, "aviso do dono");
        owner.ok("channel.update", in(space) + ",\"channel\":\"" + text + "\",\"readOnly\":false");

        owner.ok("space.update", in(space) + ",\"defaultPermissions\":" + (Permissions.CONNECT_VOICE | Permissions.INVITE));
        assertEquals("Você não tem permissão para enviar mensagens neste servidor.", member.refused("chat.send", message(text, "mudo")));
        owner.ok("space.update", in(space) + ",\"defaultPermissions\":" + Permissions.DEFAULT);

        member.frames.clear();
        owner.ok("space.mute", on(space, member.id) + ",\"minutes\":5");
        member.await("space.update", e -> e.getAsJsonObject("space").getAsJsonObject("me").get("mutedUntil").getAsLong() > 0);
        String silenced = "Você foi silenciado neste servidor e não pode enviar, editar nem reagir por enquanto.";
        assertEquals(silenced, member.refused("chat.send", message(text, "calado")));
        assertEquals(silenced, member.refused("chat.react", "\"id\":\"" + mine + "\",\"emoji\":\"😀\",\"on\":true"));
        assertEquals(silenced, member.refused("chat.edit", "\"id\":\"" + mine + "\",\"text\":\"mudado\""));
        member.say("publico", "no público ainda posso");
        owner.ok("space.mute", on(space, member.id) + ",\"minutes\":0");
        member.say(text, "voltei");
    }

    @Test
    void moderatorsDeleteAndPinButOnlyTheOwnerTouchesTheOwnersMessages() throws Exception {
        TestClient owner = person("Dona");
        TestClient moderator = person("Moderadora");
        TestClient member = person("Membro");
        JsonObject view = create(owner, "Moderado");
        String space = id(view);
        String text = channel(view, "text");
        join(moderator, owner, space);
        join(member, owner, space);
        String ownerMessage = owner.say(text, "da dona").get("id").getAsString();
        String memberMessage = member.say(text, "do membro").get("id").getAsString();
        String modMessage = moderator.say(text, "da moderadora").get("id").getAsString();

        assertEquals("Você só pode apagar as suas mensagens.", member.refused("chat.delete", "\"id\":\"" + modMessage + "\""));
        assertEquals("Você não tem permissão para fixar mensagens neste canal.",
                member.refused("chat.pin", "\"id\":\"" + modMessage + "\",\"on\":true"));
        give(owner, space, moderator.id, role(owner, space, "Mod", Permissions.MANAGE_MESSAGES));
        moderator.ok("chat.pin", "\"id\":\"" + memberMessage + "\",\"on\":true");
        assertEquals("Só quem escreveu pode editar a mensagem.",
                moderator.refused("chat.edit", "\"id\":\"" + memberMessage + "\",\"text\":\"reescrito\""));
        assertEquals("Só o dono do servidor apaga as mensagens dele.", moderator.refused("chat.delete", "\"id\":\"" + ownerMessage + "\""));
        moderator.ok("chat.delete", "\"id\":\"" + memberMessage + "\"");
        owner.ok("chat.delete", "\"id\":\"" + modMessage + "\"");

        JsonArray entries = owner.ok("space.audit", in(space)).getAsJsonArray("entries");
        String log = entries.toString();
        assertTrue(log.contains("\"chat.delete\"") && log.contains("\"chat.pin\"") && log.contains("\"member.roles\"")
                && log.contains("\"role.create\""), log);
        assertEquals(NO_PERMISSION, moderator.refused("space.audit", in(space)));
        long oldest = entries.get(entries.size() - 1).getAsJsonObject().get("at").getAsLong();
        assertEquals(0, owner.ok("space.audit", in(space) + ",\"before\":" + oldest).getAsJsonArray("entries").size());
    }

    @Test
    void theHierarchyOfRolesIsRespected() throws Exception {
        TestClient owner = person("Dona");
        TestClient chief = person("Chefe");
        TestClient helper = person("Ajudante");
        TestClient plain = person("Comum");
        JsonObject view = create(owner, "Hierarquia");
        String space = id(view);
        join(chief, owner, space);
        join(helper, owner, space);
        join(plain, owner, space);
        int powers = Permissions.MANAGE_ROLES | Permissions.KICK | Permissions.BAN | Permissions.MUTE;
        String high = role(owner, space, "Alto", powers);
        String low = role(owner, space, "Baixo", Permissions.KICK);
        // The newest goes to the bottom; the list is sent highest first.
        owner.ok("role.reorder", in(space) + ",\"roles\":[\"" + high + "\",\"" + low + "\"]");
        give(owner, space, chief.id, high);
        give(owner, space, helper.id, low);

        String blank = ",\"name\":\"x\",\"color\":\"#000000\",\"permissions\":";
        assertEquals(NO_PERMISSION, plain.refused("role.create", in(space) + blank + 0));
        assertEquals(NO_PERMISSION, plain.refused("space.kick", on(space, helper.id)));
        assertEquals(NO_PERMISSION, plain.refused("channel.create", in(space) + ",\"name\":\"x\",\"type\":\"text\""));
        assertEquals(NO_PERMISSION, plain.refused("space.update", in(space) + ",\"name\":\"tomado\""));

        // Nobody grants what they do not hold, nor reaches their own height or above.
        assertEquals(NOT_HELD, chief.refused("role.create", in(space) + blank + Permissions.MANAGE_SPACE));
        assertEquals(NOT_HELD, chief.refused("role.update",
                in(space) + ",\"role\":\"" + low + "\",\"permissions\":" + Permissions.MANAGE_CHANNELS));
        assertEquals(ROLE_ABOVE, chief.refused("role.update", in(space) + ",\"role\":\"" + high + "\",\"name\":\"Maior\""));
        assertEquals(ROLE_ABOVE, chief.refused("role.delete", in(space) + ",\"role\":\"" + high + "\""));
        assertEquals(ROLE_ABOVE, chief.refused("role.reorder", in(space) + ",\"roles\":[\"" + low + "\",\"" + high + "\"]"));
        assertEquals(ROLE_ABOVE, chief.refused("member.roles", rolesFields(space, plain.id, high)));
        assertEquals(ROLE_ABOVE, chief.refused("member.roles", rolesFields(space, chief.id)), "not even to drop their own highest");
        assertEquals("Cargo não encontrado.", chief.refused("member.roles", rolesFields(space, plain.id, "r_00000000")));
        assertEquals(OUTRANKED, helper.refused("space.kick", on(space, chief.id)));
        assertEquals(OUTRANKED, chief.refused("space.kick", on(space, owner.id)));
        assertEquals(OUTRANKED, chief.refused("space.ban", on(space, owner.id)));
        assertEquals(OUTRANKED, chief.refused("space.mute", on(space, owner.id) + ",\"minutes\":5"));
        assertEquals(OUTRANKED, chief.refused("member.roles", rolesFields(space, owner.id, low)));
        assertEquals(OUTRANKED, chief.refused("member.nick", on(space, owner.id) + ",\"nick\":\"x\""));
        assertEquals("Você não pode fazer isso com você mesmo.", chief.refused("space.kick", on(space, chief.id)));
        assertEquals(NO_PERMISSION, plain.refused("member.nick", on(space, helper.id) + ",\"nick\":\"x\""));
        assertEquals("Escolha uma cor no formato #rrggbb.",
                owner.refused("role.create", in(space) + ",\"name\":\"x\",\"color\":\"red\",\"permissions\":0"));

        give(chief, space, plain.id, low);
        chief.ok("member.nick", on(space, plain.id) + ",\"nick\":\"Novato\"");
        plain.ok("member.nick", in(space) + ",\"nick\":\"Eu mesmo\"");
        assertEquals(OUTRANKED, helper.refused("space.kick", on(space, plain.id)), "equal rank");
        assertEquals("Você já é o dono do servidor.", owner.refused("space.transfer", on(space, owner.id)));
        assertEquals("Só o dono pode transferir o servidor.", chief.refused("space.transfer", on(space, plain.id)));
        assertEquals("Só o dono pode apagar o servidor.", chief.refused("space.delete", in(space) + ",\"confirm\":\"Hierarquia\""));

        // Deleting a role takes it from whoever held it.
        JsonObject after = owner.ok("role.delete", in(space) + ",\"role\":\"" + low + "\"").getAsJsonObject("space");
        assertEquals(1, after.getAsJsonArray("roles").size());
        assertEquals(1, after.getAsJsonArray("roles").get(0).getAsJsonObject().get("position").getAsInt());
        for (JsonElement m : owner.ok("space.members", in(space)).getAsJsonArray("members")) {
            assertFalse(m.getAsJsonObject().getAsJsonArray("roles").toString().contains(low));
        }

        chief.frames.clear();
        owner.ok("space.transfer", on(space, chief.id));
        chief.await("space.update", e -> e.getAsJsonObject("space").get("owner").getAsString().equals(chief.id));
        assertEquals("Só o dono pode transferir o servidor.", owner.refused("space.transfer", on(space, plain.id)));
        owner.ok("space.leave", in(space));
    }

    @Test
    void managementByDefaultWithoutARoleCannotCreateRoles() throws Exception {
        TestClient owner = person("Dona");
        TestClient member = person("Membro");
        String space = id(create(owner, "Sem cargo"));
        join(member, owner, space);
        owner.ok("space.update", in(space) + ",\"defaultPermissions\":" + (Permissions.DEFAULT | Permissions.MANAGE_ROLES
                | Permissions.MANAGE_SPACE));
        assertEquals("Você precisa ter um cargo para criar outros abaixo dele.",
                member.refused("role.create", in(space) + ",\"name\":\"x\",\"color\":\"#000000\",\"permissions\":0"));
        assertEquals(NOT_HELD, member.refused("space.update", in(space) + ",\"defaultPermissions\":" + Permissions.ALL));
        assertEquals("Permissões inválidas.", member.refused("space.update", in(space) + ",\"defaultPermissions\":4096"));
    }

    @Test
    void kickBanAndUnban() throws Exception {
        TestClient owner = person("Dona");
        TestClient member = person("Membro");
        TestClient desk = member.secondDevice().connect("Membro", "[]", true, true).ready();
        TestClient later = person("Depois");
        JsonObject view = create(owner, "Portaria");
        String space = id(view);
        String text = channel(view, "text");
        join(member, owner, space);
        byte[] file = "conteudo".getBytes(StandardCharsets.UTF_8);
        String upload = TestClient.json(owner.upload("a.txt", "text/plain", file).body()).get("id").getAsString();
        owner.ok("chat.send", message(text, "com arquivo") + ",\"attachments\":[\"" + upload + "\"]");
        assertEquals(200, member.get("/api/files/" + upload).statusCode());

        owner.ok("space.kick", on(space, member.id) + ",\"reason\":\"teste\"");
        assertEquals("kicked", member.next("space.remove").get("reason").getAsString());
        assertEquals("kicked", desk.next("space.remove").get("reason").getAsString(), "every device");
        assertEquals(404, member.get("/api/files/" + upload).statusCode(), "the files go with the access");
        assertEquals(NOT_IN_CHAT, desk.refused("chat.history", history(text)));
        assertEquals("Essa pessoa não participa do servidor.", owner.refused("space.kick", on(space, member.id)));

        join(member, owner, space);
        String invite = invite(owner, space);
        owner.ok("space.ban", on(space, member.id) + ",\"reason\":\"spam\"");
        member.await("space.remove", e -> e.get("reason").getAsString().equals("banned"));
        assertEquals("Você foi banido deste servidor.", member.refused("space.join", "\"invite\":\"" + invite + "\""));
        owner.ok("space.ban", on(space, later.id));
        assertEquals("Você foi banido deste servidor.", later.refused("space.join", "\"invite\":\"" + invite + "\""), "banned before joining");
        JsonArray bans = owner.ok("space.bans", in(space)).getAsJsonArray("bans");
        assertEquals(2, bans.size());
        assertTrue(bans.toString().contains("\"Membro\"") && bans.toString().contains("spam"));
        owner.ok("space.unban", on(space, member.id));
        assertEquals("Essa pessoa não está banida deste servidor.", owner.refused("space.unban", on(space, member.id)));
        member.ok("space.join", "\"invite\":\"" + invite + "\"");
        assertEquals(NO_PERMISSION, member.refused("space.bans", in(space)));
        assertEquals(NO_PERMISSION, member.refused("space.unban", on(space, later.id)));
        assertEquals(NO_PERMISSION, member.refused("space.ban", on(space, later.id)));
        assertEquals(NO_PERMISSION, member.refused("space.mute", on(space, owner.id) + ",\"minutes\":1"));
    }

    @Test
    void channelsAreManagedWithTheirRulesAndTakeTheirHistoryWithThem() throws Exception {
        TestClient owner = person("Dona");
        TestClient member = person("Membro");
        JsonObject view = create(owner, "Canais");
        String space = id(view);
        String general = channel(view, "text");
        String voice = channel(view, "voice");
        join(member, owner, space);
        assertEquals("O servidor precisa de pelo menos um canal de texto.",
                owner.refused("channel.delete", in(space) + ",\"channel\":\"" + general + "\""));
        assertEquals("O canal precisa ser de texto ou de voz.",
                owner.refused("channel.create", in(space) + ",\"name\":\"x\",\"type\":\"video\""));
        member.frames.clear();
        JsonObject made = owner.ok("channel.create", in(space) + ",\"name\":\"novidades\",\"type\":\"text\","
                + "\"category\":\"Avisos\",\"topic\":\"o que chegou\"").getAsJsonObject("space");
        String news = made.getAsJsonArray("channels").get(2).getAsJsonObject().get("id").getAsString();
        member.await("space.update", e -> e.getAsJsonObject("space").getAsJsonArray("channels").size() == 3);
        member.say(news, "já posso usar o canal novo");
        assertEquals("Envie a lista com todos os canais, na nova ordem.",
                owner.refused("channel.reorder", in(space) + ",\"channels\":[\"" + news + "\"]"));
        assertEquals("Canal não encontrado.", owner.refused("channel.reorder",
                in(space) + ",\"channels\":[\"" + news + "\",\"" + general + "\",\"c_0000000000000000\"]"));
        JsonObject ordered = owner.ok("channel.reorder", in(space) + ",\"channels\":[\"" + news + "\",\"" + voice + "\",\""
                + general + "\"]").getAsJsonObject("space");
        assertEquals(news, ordered.getAsJsonArray("channels").get(0).getAsJsonObject().get("id").getAsString());

        // A channel of another space cannot be touched through this one.
        String foreign = channel(create(member, "Outro"), "text");
        assertEquals("Canal não encontrado.", owner.refused("channel.delete", in(space) + ",\"channel\":\"" + foreign + "\""));
        assertEquals("Canal não encontrado.", owner.refused("channel.update", in(space) + ",\"channel\":\"" + foreign + "\",\"name\":\"y\""));

        String upload = TestClient.json(member.upload("n.txt", "text/plain", "x".getBytes()).body()).get("id").getAsString();
        member.ok("chat.send", message(news, "vai junto") + ",\"attachments\":[\"" + upload + "\"]");
        member.ok("chat.read", "\"chat\":\"" + news + "\",\"seq\":999999");
        owner.ok("channel.delete", in(space) + ",\"channel\":\"" + news + "\"");
        assertEquals(NOT_IN_CHAT, member.refused("chat.history", history(news)));
        assertFalse(Saveable.exists(Attachment.class, upload));
        assertFalse(Files.exists(AttachmentStore.path(upload)));
        assertTrue(Saveable.findByField(StoredMessage.class, "chat", news).isEmpty());

        // The ceiling of channels, filled straight in the database.
        Saveable.mutate(Space.class, space, stored -> {
            List<Space.Channel> channels = new ArrayList<>(stored.getChannels());
            while (channels.size() < 50) {
                channels.add(new Space.Channel("c_" + String.format("%016x", channels.size()), "c", "text", "", "", false, channels.size()));
            }
            stored.setChannels(channels);
        });
        assertEquals("Este servidor já tem 50 canais.", owner.refused("channel.create", in(space) + ",\"name\":\"x\",\"type\":\"text\""));
    }

    @Test
    void limitsOfSpacesAndMembersHold() throws Exception {
        TestClient owner = person("Colecionadora");
        String first = null;
        for (int i = 0; i < 20; i++) {
            String made = id(create(owner, "Servidor " + i));
            first = first == null ? made : first;
        }
        assertEquals("Você já é dono de 20 servidores. Apague algum antes de criar outro.",
                owner.refused("space.create", "\"name\":\"x\""));
        String full = first;
        for (int i = 0; i < 499; i++) {
            SpaceMember member = new SpaceMember();
            member.setId(SpaceMember.key(full, String.format("%020x", i)));
            member.setSpace(full);
            member.setPerson(String.format("%020x", i));
            member.save();
        }
        TestClient late = person("Atrasado");
        assertEquals("Este servidor já tem 500 membros.", late.refused("space.join", "\"invite\":\"" + invite(owner, full) + "\""));
    }

    @Test
    void deletingASpaceRemovesEverythingInItAndAnAdministratorCanDoIt() throws Exception {
        TestClient owner = person("Dona");
        TestClient member = person("Membro");
        JsonObject view = create(owner, "Efemero");
        String space = id(view);
        String text = channel(view, "text");
        join(member, owner, space);
        String upload = TestClient.json(owner.upload("e.txt", "text/plain", "x".getBytes()).body()).get("id").getAsString();
        owner.ok("chat.send", message(text, "adeus") + ",\"attachments\":[\"" + upload + "\"]");
        assertEquals("Para apagar, digite o nome do servidor exatamente como ele é.",
                owner.refused("space.delete", in(space) + ",\"confirm\":\"efemero\""));
        assertEquals("Você não participa deste servidor.",
                person("Fora").refused("space.delete", in(space) + ",\"confirm\":\"Efemero\""));
        owner.ok("space.delete", in(space) + ",\"confirm\":\"Efemero\"");
        assertEquals("deleted", member.next("space.remove").get("reason").getAsString());
        assertFalse(Saveable.exists(Space.class, space));
        assertTrue(Saveable.findByField(SpaceMember.class, "space", space).isEmpty());
        assertTrue(Saveable.findByField(StoredMessage.class, "chat", text).isEmpty());
        assertFalse(Files.exists(AttachmentStore.path(upload)));
        assertEquals(NOT_IN_CHAT, member.refused("chat.history", history(text)));

        TestClient admin = person("Admin");
        String other = id(create(owner, "Alvo do admin"));
        assertEquals("Você não participa deste servidor.",
                admin.refused("space.delete", in(other) + ",\"confirm\":\"Alvo do admin\""));
        admin.admin();
        owner.frames.clear();
        admin.ok("space.delete", in(other) + ",\"confirm\":\"Alvo do admin\"");
        assertEquals(other, owner.next("space.remove").get("id").getAsString());
        assertNotEquals(0, admin.ok("admin.audit", "").getAsJsonArray("entries").size());
    }

    @Test
    void callsOfAChannelReachOnlyItsMembersAndNeedThePermissionToConnect() throws Exception {
        TestClient owner = person("Dona");
        TestClient speaker = person("Fala");
        TestClient listener = person("Calado");
        TestClient outsider = person("Fora");
        JsonObject view = create(owner, "Vozes");
        String space = id(view);
        String voice = channel(view, "voice");
        String text = channel(view, "text");
        join(speaker, owner, space);
        join(listener, owner, space);
        String caller = role(owner, space, "Pode falar", Permissions.CONNECT_VOICE);
        owner.ok("space.update", in(space) + ",\"defaultPermissions\":" + Permissions.SEND);
        give(owner, space, speaker.id, caller);
        Thread.sleep(300);
        owner.frames.clear();
        speaker.frames.clear();
        listener.frames.clear();
        outsider.frames.clear();

        speaker.send(call(voice, voice, true));
        assertEquals(speaker.id, owner.next("route").get("from").getAsString());
        assertEquals(speaker.id, listener.next("route").get("from").getAsString(), "members see who is in the call");
        assertFalse(outsider.received("route", 300));

        listener.send(call(voice, voice, true));
        listener.send(signal(speaker.id, voice));
        speaker.send(call(text, text, true));
        outsider.send(call(voice, voice, true));
        outsider.send(call("*", voice, true));
        outsider.send(signal(owner.id, voice));
        speaker.send(signal(outsider.id, voice));
        assertFalse(owner.received("route", 400), "no permission, a text channel or not a member");
        assertFalse(speaker.received("route", 0));
        assertFalse(outsider.received("route", 0));

        speaker.send("{\"t\":\"route\",\"to\":\"" + outsider.id + "\",\"f\":{\"t\":\"rooms\",\"rooms\":[{\"room\":\"" + voice
                + "\"},{\"room\":\"publico\"}]}}");
        assertEquals("[{\"room\":\"publico\"}]", outsider.next("route").getAsJsonObject("f").getAsJsonArray("rooms").toString());
        speaker.send(signal(owner.id, voice));
        assertEquals("sig", owner.next("route").getAsJsonObject("f").get("t").getAsString());

        owner.ok("space.kick", on(space, speaker.id));
        listener.frames.clear();
        speaker.send(call(voice, voice, true));
        speaker.send(call(voice, voice, false));
        assertFalse(listener.received("route", 300));
    }

    private static String call(String to, String room, boolean joined) {
        return "{\"t\":\"route\",\"to\":\"" + to + "\",\"f\":{\"t\":\"call\",\"room\":\"" + room + "\",\"joined\":" + joined + "}}";
    }

    private static String signal(String to, String room) {
        return "{\"t\":\"route\",\"to\":\"" + to + "\",\"f\":{\"t\":\"sig\",\"room\":\"" + room + "\"}}";
    }
}
