package br.com.angatusistemas.voicerelay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.AuditEntry;
import br.com.angatusistemas.voicerelay.entities.Profile;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

/**
 * Reports, the audit log, the administrator's panel and the server settings on the real server, and that none of it
 * answers anyone without an active administrator mode.
 *
 * @author Angatu Sistemas
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AdminPanelTest {

    private static final String INACTIVE = "Ative o modo administrador para fazer isso.";

    @BeforeAll
    static void start() throws Exception {
        System.setProperty("angatu.admin.password", TestClient.ADMIN_PASSWORD);
        TestClient.startServer();
    }

    private static TestClient person(String name) throws Exception {
        return TestClient.modern(name, "[]").ready();
    }

    private static TestClient administrator(String name) throws Exception {
        TestClient admin = person(name);
        admin.admin();
        return admin;
    }

    private static JsonObject find(JsonArray list, String id) {
        for (JsonElement element : list) {
            if (element.getAsJsonObject().get("id").getAsString().equals(id)) {
                return element.getAsJsonObject();
            }
        }
        throw new AssertionError(id + " not in " + list);
    }

    @Test
    @Order(1)
    void nothingOfThePanelAnswersWithoutActiveAdministratorMode() throws Exception {
        TestClient someone = person("Curiosa");
        List<String> requests = List.of("admin.overview", "admin.people", "admin.spaces", "admin.space.delete", "admin.audit",
                "admin.settings.get", "admin.settings.set", "admin.reports", "admin.report.resolve", "admin.nothing");
        for (String request : requests) {
            assertEquals(INACTIVE, someone.refused(request, ""), request);
        }
        someone.admin();
        assertEquals("Este pedido não existe.", someone.refused("admin.nothing", ""));
        someone.ok("admin.mode", "\"active\":false");
        for (String request : requests) {
            assertEquals(INACTIVE, someone.refused(request, "\"motd\":\"x\""), request);
        }
    }

    @Test
    @Order(2)
    void reportsKeepACopyAndOnlyCoverWhatTheReporterReads() throws Exception {
        TestClient admin = administrator("Moderação");
        TestClient inactive = administrator("Ausente");
        inactive.ok("admin.mode", "\"active\":false");
        TestClient ana = person("Ana");
        TestClient bia = person("Bia");
        TestClient cid = person("Cid");
        JsonObject said = bia.say("dm:" + ana.id, "ofensa terrível");
        String id = said.get("id").getAsString();

        assertEquals("Mensagem não encontrada.", cid.refused("report.create", "\"message\":\"" + id + "\",\"reason\":\"curiosidade\""),
                "nothing leaks through a report");
        assertEquals("Explique o motivo com 3 a 500 caracteres.", ana.refused("report.create", "\"message\":\"" + id + "\",\"reason\":\"a\""));
        assertEquals("Explique o motivo com 3 a 500 caracteres.",
                ana.refused("report.create", "\"message\":\"" + id + "\",\"reason\":\"" + "m".repeat(501) + "\""));
        assertEquals("Você não pode denunciar a si mesmo.", bia.refused("report.create", "\"message\":\"" + id + "\",\"reason\":\"sou eu\""));
        assertEquals("A pessoa indicada não é quem escreveu essa mensagem.", ana.refused("report.create",
                "\"message\":\"" + id + "\",\"person\":\"" + cid.id + "\",\"reason\":\"errado\""));
        assertEquals("Escolha a mensagem ou a pessoa que você quer denunciar.", ana.refused("report.create", "\"reason\":\"nada\""));
        assertEquals("Escolha a mensagem ou a pessoa que você quer denunciar.",
                ana.refused("report.create", "\"person\":\"" + "9".repeat(20) + "\",\"reason\":\"ninguém\""));

        admin.frames.clear();
        inactive.frames.clear();
        String report = ana.ok("report.create", "\"message\":\"" + id + "\",\"reason\":\"me ofendeu\"").get("id").getAsString();
        JsonObject event = admin.next("admin.report");
        assertEquals(1, event.get("openReports").getAsInt());
        assertEquals(report, event.getAsJsonObject("report").get("id").getAsString());
        assertEquals(said.get("seq").getAsLong(), event.getAsJsonObject("report").get("seq").getAsLong());
        assertFalse(inactive.received("admin.report", 300));
        assertEquals(report, ana.ok("report.create", "\"message\":\"" + id + "\",\"reason\":\"de novo\"").get("id").getAsString());

        bia.ok("chat.edit", "\"id\":\"" + id + "\",\"text\":\"nada aqui\"");
        bia.ok("chat.delete", "\"id\":\"" + id + "\"");
        JsonObject kept = find(admin.ok("admin.reports", "\"status\":\"open\"").getAsJsonArray("reports"), report);
        assertEquals("ofensa terrível", kept.get("text").getAsString());
        assertEquals(said.get("seq").getAsLong(), kept.get("seq").getAsLong());
        assertEquals(bia.id, kept.get("person").getAsString());
        assertEquals("Bia", kept.get("personName").getAsString());
        assertEquals(ana.id, kept.get("reporter").getAsString());
        assertTrue(kept.get("chat").getAsString().startsWith("dm:"));
        assertEquals("me ofendeu", kept.get("reason").getAsString());

        assertEquals("Marque a denúncia como resolvida ou descartada.",
                admin.refused("admin.report.resolve", "\"id\":\"" + report + "\",\"status\":\"open\""));
        assertEquals("Denúncia não encontrada.", admin.refused("admin.report.resolve", "\"id\":\"x\",\"status\":\"resolved\""));
        JsonObject resolved = admin.ok("admin.report.resolve", "\"id\":\"" + report + "\",\"status\":\"resolved\",\"note\":\"avisado\"")
                .getAsJsonObject("report");
        assertEquals("resolved", resolved.get("status").getAsString());
        assertEquals("avisado", resolved.get("note").getAsString());
        assertEquals(admin.id, resolved.get("resolvedBy").getAsString());
        assertEquals(0, admin.ok("admin.reports", "\"status\":\"open\"").getAsJsonArray("reports").size());
        assertEquals(1, admin.ok("admin.reports", "").getAsJsonArray("reports").size());
        assertEquals("Situação de denúncia inválida.", admin.refused("admin.reports", "\"status\":\"todas\""));

        // Five in ten minutes for each person.
        for (int i = 0; i < 4; i++) {
            TestClient target = person("Alvo " + i);
            ana.ok("report.create", "\"person\":\"" + target.id + "\",\"reason\":\"insistente\"");
        }
        assertEquals("Você fez denúncias demais em pouco tempo. Espere alguns minutos.",
                ana.refused("report.create", "\"person\":\"" + cid.id + "\",\"reason\":\"mais uma\""));
    }

    @Test
    @Order(3)
    void thePanelShowsTheServerItsPeopleAndItsSpaces() throws Exception {
        TestClient admin = administrator("Gerência");
        TestClient joao = person("João Álvares");
        TestClient silenced = person("Calada");
        TestClient gone = new TestClient().connect("Expulso", "[]", true, true, "203.0.113.9").ready();
        admin.ok("admin.mute", "\"id\":\"" + silenced.id + "\",\"minutes\":10");
        admin.ok("admin.ban", "\"id\":\"" + gone.id + "\",\"reason\":\"spam\"");
        joao.say("publico", "oi");
        String space = SpaceTest.id(SpaceTest.create(joao, "Painel"));

        JsonObject overview = admin.ok("admin.overview", "");
        for (String field : List.of("online", "sessions", "people", "spaces", "messageCount", "messageBytes", "attachmentBytes",
                "attachmentLimit", "mediaBytes", "mediaLimit", "openReports", "uptimeMs", "memoryUsed", "memoryMax")) {
            assertTrue(overview.has(field), field);
        }
        assertTrue(overview.get("online").getAsInt() >= 3);
        assertTrue(overview.get("people").getAsInt() >= 4);
        assertTrue(overview.get("spaces").getAsInt() >= 1);
        assertTrue(overview.get("memoryUsed").getAsLong() > 0);

        JsonArray found = admin.ok("admin.people", "\"q\":\"joao alv\"").getAsJsonArray("people");
        assertEquals(1, found.size());
        JsonObject person = find(found, joao.id);
        assertTrue(person.get("online").getAsBoolean());
        assertFalse(person.get("banned").getAsBoolean());
        assertEquals(0, person.get("mutedUntil").getAsLong());
        assertFalse(person.get("admin").getAsBoolean());
        assertEquals(1, admin.ok("admin.people", "\"q\":\"" + joao.id.substring(0, 10) + "\"").getAsJsonArray("people").size());
        assertEquals(0, admin.ok("admin.people", "\"q\":\"%\"").getAsJsonArray("people").size());
        assertTrue(find(admin.ok("admin.people", "\"q\":\"calada\"").getAsJsonArray("people"), silenced.id)
                .get("mutedUntil").getAsLong() > 0);
        assertTrue(find(admin.ok("admin.people", "\"q\":\"expulso\"").getAsJsonArray("people"), gone.id).get("banned").getAsBoolean());
        assertTrue(find(admin.ok("admin.people", "\"q\":\"gerência\"").getAsJsonArray("people"), admin.id).get("admin").getAsBoolean());

        // Pages of fifty, the most recently seen first.
        for (int i = 0; i < 60; i++) {
            Profile profile = new Profile();
            profile.setId(String.format("%020x", i + 1));
            profile.setName("Antiga " + i);
            profile.setSearchName("antiga " + i);
            profile.setLastSeen(i + 1);
            profile.save();
        }
        JsonObject page = admin.ok("admin.people", "\"q\":\"antiga\"");
        assertEquals(50, page.getAsJsonArray("people").size());
        assertEquals("Antiga 59", page.getAsJsonArray("people").get(0).getAsJsonObject().get("name").getAsString());
        JsonObject rest = admin.ok("admin.people", "\"q\":\"antiga\",\"offset\":" + page.get("next").getAsInt());
        assertEquals(10, rest.getAsJsonArray("people").size());
        assertEquals(0, rest.get("next").getAsInt());

        JsonObject listed = find(admin.ok("admin.spaces", "").getAsJsonArray("spaces"), space);
        assertEquals("Painel", listed.get("name").getAsString());
        assertEquals(joao.id, listed.get("owner").getAsString());
        assertEquals("João Álvares", listed.get("ownerName").getAsString());
        assertEquals(1, listed.get("memberCount").getAsInt());
        assertEquals(2, listed.get("channels").getAsInt());
        assertEquals("Para apagar, digite o nome do servidor exatamente como ele é.",
                admin.refused("admin.space.delete", "\"space\":\"" + space + "\",\"confirm\":\"outro\""));
        assertEquals("Servidor não encontrado.", admin.refused("admin.space.delete", "\"space\":\"s_0000000000000000\",\"confirm\":\"x\""));
        joao.frames.clear();
        admin.ok("admin.space.delete", "\"space\":\"" + space + "\",\"confirm\":\"Painel\"");
        assertEquals("deleted", joao.next("space.remove").get("reason").getAsString());

        JsonArray entries = admin.ok("admin.audit", "").getAsJsonArray("entries");
        String log = entries.toString();
        for (String action : List.of("admin.mute", "admin.ban", "admin.space.delete", "admin.report.resolve")) {
            assertTrue(log.contains("\"" + action + "\""), action + " missing in " + log);
        }
        JsonObject newest = entries.get(0).getAsJsonObject();
        assertEquals("admin.space.delete", newest.get("action").getAsString());
        assertEquals("Gerência", newest.get("byName").getAsString());
        assertEquals("", newest.get("space").getAsString());
        JsonArray older = admin.ok("admin.audit", "\"before\":" + newest.get("at").getAsLong()).getAsJsonArray("entries");
        assertEquals(entries.size() - 1, older.size());

        admin.ok("admin.clear", "\"chat\":\"publico\"");
        assertTrue(admin.ok("admin.audit", "").toString().contains("admin.clear"));
    }

    @Test
    @Order(4)
    void theAuditLogKeepsABoundedNumberAndTheServersOwnEntriesLast() throws Exception {
        Saveable.transaction(() -> {
            for (int i = 0; i < 5200; i++) {
                AuditEntry entry = new AuditEntry();
                entry.setAt(1_000 + i);
                entry.setAction("channel.update");
                entry.setSpace("s_000000000000000" + (i % 10));
                entry.setBy("a".repeat(20));
                entry.setTarget("");
                entry.setDetail("");
                entry.save();
            }
        });
        TestClient admin = administrator("Arquivo");
        long server = Saveable.findByField(AuditEntry.class, "space", "").size();
        TestClient target = person("Registrado");
        admin.ok("admin.mute", "\"id\":\"" + target.id + "\",\"minutes\":1");
        assertEquals(5000, Saveable.count(AuditEntry.class));
        assertEquals(server + 1, Saveable.findByField(AuditEntry.class, "space", "").size(), "space entries are the ones dropped");
        assertEquals(100, admin.ok("admin.audit", "").getAsJsonArray("entries").size());
    }

    @Test
    @Order(5)
    void settingsAreCheckedSpreadAndObeyed() throws Exception {
        TestClient admin = administrator("Ajustes");
        TestClient member = person("Usuária");
        JsonObject defaults = admin.ok("admin.settings.get", "").getAsJsonObject("settings");
        assertEquals("", defaults.get("motd").getAsString());
        assertEquals("anyone", defaults.get("spaceCreation").getAsString());
        assertEquals(25L * 1024 * 1024, defaults.get("maxUploadBytes").getAsLong());
        assertEquals(10L * 1024 * 1024 * 1024, defaults.get("attachmentLimitBytes").getAsLong());
        assertEquals(1024L * 1024 * 1024, defaults.get("mediaLimitBytes").getAsLong());
        assertEquals(10, defaults.get("sendsPerTenSeconds").getAsInt());

        assertEquals("Nenhuma configuração para alterar.", admin.refused("admin.settings.set", ""));
        assertEquals("A mensagem do dia pode ter até 500 caracteres.",
                admin.refused("admin.settings.set", "\"motd\":\"" + "m".repeat(501) + "\""));
        assertEquals("Escolha quem pode criar servidores: todos ou só administradores.",
                admin.refused("admin.settings.set", "\"spaceCreation\":\"ninguem\""));
        for (String wrong : List.of("\"maxUploadBytes\":0", "\"maxUploadBytes\":26214401", "\"maxUploadBytes\":\"10\"")) {
            assertEquals("O tamanho máximo de anexo vai de 1 byte a 25 MB.", admin.refused("admin.settings.set", wrong));
        }
        assertEquals("O espaço para anexos precisa ser de pelo menos 100 MB.",
                admin.refused("admin.settings.set", "\"attachmentLimitBytes\":104857599"));
        assertEquals("O espaço para fotos e GIFs precisa ser de pelo menos 50 MB.",
                admin.refused("admin.settings.set", "\"mediaLimitBytes\":52428799"));
        for (String wrong : List.of("\"sendsPerTenSeconds\":0", "\"sendsPerTenSeconds\":61")) {
            assertEquals("O limite de envio vai de 1 a 60 mensagens a cada 10 segundos.", admin.refused("admin.settings.set", wrong));
        }
        assertEquals("Escolha quem pode criar servidores: todos ou só administradores.",
                admin.refused("admin.settings.set", "\"motd\":\"não vale\",\"spaceCreation\":\"x\""));
        assertEquals("", admin.ok("admin.settings.get", "").getAsJsonObject("settings").get("motd").getAsString(), "all or nothing");

        member.frames.clear();
        JsonObject changed = admin.ok("admin.settings.set", "\"motd\":\"Bem-vindos!\",\"spaceCreation\":\"admins\","
                + "\"maxUploadBytes\":1048576,\"sendsPerTenSeconds\":2,\"mediaLimitBytes\":52428800").getAsJsonObject("settings");
        assertEquals(2, changed.get("sendsPerTenSeconds").getAsInt());
        JsonObject event = member.next("server.settings").getAsJsonObject("settings");
        assertEquals("Bem-vindos!", event.get("motd").getAsString());
        assertEquals("admins", event.get("spaceCreation").getAsString());
        assertEquals(1048576, event.get("maxUploadBytes").getAsLong());
        assertEquals(3, event.size(), "only what is public");
        TestClient newcomer = person("Nova");
        assertEquals("Bem-vindos!", newcomer.welcome.getAsJsonObject("server").get("motd").getAsString());

        assertEquals("Neste servidor, só administradores criam servidores novos.", member.refused("space.create", "\"name\":\"x\""));
        admin.ok("space.create", "\"name\":\"Oficial\"");
        HttpResponse<byte[]> large = member.upload("g.bin", "application/octet-stream", new byte[1048577]);
        assertEquals(413, large.statusCode());
        assertTrue(new String(large.body(), StandardCharsets.UTF_8).contains("O arquivo passa de 1 MB."));
        assertEquals(201, member.upload("p.bin", "application/octet-stream", new byte[1048576]).statusCode());
        member.say("publico", "um");
        member.say("publico", "dois");
        assertEquals("Você está enviando mensagens rápido demais. Espere alguns segundos.",
                member.refused("chat.send", "\"chat\":\"publico\",\"nonce\":\"" + TestClient.nonce() + "\",\"text\":\"três\""));
        assertEquals("52428800", Long.toString(admin.ok("admin.overview", "").get("mediaLimit").getAsLong()));
        assertTrue(admin.ok("admin.audit", "").toString().contains("admin.settings.set"));
    }

    @Test
    @Order(6)
    void aScriptRepeatingRequestsIsSlowedDown() throws Exception {
        TestClient eager = person("Apressada");
        int accepted = 0;
        for (int i = 0; i < 90; i++) {
            accepted += eager.ask("space.list", "").get("ok").getAsBoolean() ? 1 : 0;
        }
        assertTrue(accepted >= 60 && accepted < 90, "reads: " + accepted);
        accepted = 0;
        for (int i = 0; i < 45; i++) {
            accepted += eager.ask("profile.set", "\"status\":\"idle\"").get("ok").getAsBoolean() ? 1 : 0;
        }
        assertTrue(accepted >= 30 && accepted < 45, "writes: " + accepted);
    }
}
