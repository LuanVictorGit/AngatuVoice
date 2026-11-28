package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Admin;
import br.com.angatusistemas.voicerelay.entities.Ban;
import br.com.angatusistemas.voicerelay.entities.Mute;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.SlidingWindow;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Administration: who proved the server's password, whether their administrator mode is on, and the powers that only
 * work while it is: kick, ban, mute, clear a chat or every message, and the panel. Administrators cannot act on each other.
 *
 * @author Angatu Sistemas
 */
public final class AdminService {

    private static final String WIPE_CONFIRMATION = "APAGAR TUDO";
    private static final int MAX_ATTEMPTS = 5;
    private static final long ATTEMPT_WINDOW_MS = 600_000;
    private static final int MAX_MUTE_MINUTES = 43_200;
    private static final int MAX_REASON = 200;
    private static final int MAX_BANS_LISTED = 500;
    private static final SlidingWindow FAILURES = new SlidingWindow(MAX_ATTEMPTS, ATTEMPT_WINDOW_MS);
    private static final ReentrantLock CHECKING = new ReentrantLock();

    private AdminService() {
    }

    public static void start() {
        Saveable.createIndex(Ban.class, "address");
        Saveable.createIndex(Admin.class, "active");
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        if ("admin.login".equals(type)) {
            return login(session, Fields.text(frame, "password"));
        }
        if ("admin.mode".equals(type)) {
            return mode(session, Fields.flag(frame, "active"));
        }
        if (!powers(session.id)) {
            throw new Refusal("Ative o modo administrador para fazer isso.");
        }
        return switch (type) {
            case "admin.kick" -> kick(session, frame);
            case "admin.ban" -> ban(session, frame);
            case "admin.unban" -> unban(session, frame);
            case "admin.mute" -> mute(session, frame);
            case "admin.clear" -> clear(session, frame);
            case "admin.bans" -> bans();
            case "admin.stats" -> stats();
            case "admin.wipe" -> wipe(session, frame);
            default -> AdminPanel.handle(session, type, frame);
        };
    }

    private static JsonObject login(Session session, String password) {
        String expected = System.getProperty("angatu.admin.password", System.getenv("ADMIN_PASSWORD"));
        if (expected == null || expected.isBlank()) {
            throw new Refusal("O acesso de administrador não está configurado neste servidor.");
        }
        check(session, expected, password);
        Admin admin = Saveable.findById(Admin.class, session.id);
        if (admin == null) {
            admin = new Admin();
            admin.setId(session.id);
            admin.setSince(System.currentTimeMillis());
        }
        admin.setActive(true);
        admin.save();
        return announce(session.id);
    }

    // One check at a time, so guesses sent together cannot all pass the count before any of them is counted.
    private static void check(Session session, String expected, String password) {
        String byPerson = "id:" + session.id;
        String byAddress = "ip:" + session.address;
        CHECKING.lock();
        try {
            if (!FAILURES.fits(byPerson) || !FAILURES.fits(byAddress)) {
                throw new Refusal("Muitas tentativas. Tente de novo daqui a alguns minutos.");
            }
            if (!MessageDigest.isEqual(sha256(expected), sha256(password))) {
                FAILURES.record(byPerson);
                FAILURES.record(byAddress);
                throw new Refusal("Senha incorreta.");
            }
        } finally {
            CHECKING.unlock();
        }
    }

    private static JsonObject mode(Session session, boolean active) {
        Admin admin = Saveable.mutate(Admin.class, session.id, stored -> stored.setActive(active));
        if (admin == null) {
            throw new Refusal("Você ainda não entrou como administrador.");
        }
        return announce(session.id);
    }

    /* Every device of the person learns the new state at once, and the one that asked gets it in its answer. */
    private static JsonObject announce(String person) {
        JsonObject state = status(person);
        JsonObject event = state.deepCopy();
        event.addProperty("t", "admin");
        NetHub.toPerson(person, event.toString(), null);
        JsonObject answer = new JsonObject();
        answer.add("admin", state);
        return answer;
    }

    static void toActiveAdministrators(String json) {
        Saveable.query(Admin.class, "SELECT data FROM " + Saveable.tableName(Admin.class) + " WHERE json_extract(data,'$.active')=1")
                .forEach(admin -> NetHub.toPerson(admin.getId(), json, null));
    }

    private static JsonObject kick(Session session, JsonObject frame) {
        String target = target(session, frame);
        JsonObject notice = new JsonObject();
        notice.addProperty("t", "kicked");
        notice.addProperty("reason", reason(frame));
        NetHub.dismiss(target, notice.toString(), NetHub.CLOSE_KICKED, "kicked");
        AuditLog.record(session.id, "admin.kick", target, reason(frame), "");
        return new JsonObject();
    }

    private static JsonObject ban(Session session, JsonObject frame) {
        String target = target(session, frame);
        Session latest = NetHub.latest(target);
        Ban ban = new Ban();
        ban.setId(target);
        ban.setAddress(latest != null && isPublic(latest.address) ? latest.address : null);
        ban.setReason(reason(frame));
        ban.setBy(session.id);
        ban.setAt(System.currentTimeMillis());
        ban.save();
        NetHub.dismiss(target, "{\"t\":\"banned\"}", NetHub.CLOSE_REFUSED, "banned");
        AuditLog.record(session.id, "admin.ban", target, ban.getReason(), "");
        return new JsonObject();
    }

    private static JsonObject unban(Session session, JsonObject frame) {
        String target = Fields.text(frame, "id");
        if (!Ids.matches(Ids.PERSON, target) || !Saveable.deleteById(Ban.class, target)) {
            throw new Refusal("Essa pessoa não está banida.");
        }
        AuditLog.record(session.id, "admin.unban", target, "", "");
        return new JsonObject();
    }

    private static JsonObject mute(Session session, JsonObject frame) {
        String target = target(session, frame);
        long minutes = Math.clamp(Fields.number(frame, "minutes").orElseThrow(() -> new Refusal("Informe por quantos minutos.")),
                0, MAX_MUTE_MINUTES);
        long until = 0;
        if (minutes == 0) {
            Saveable.deleteById(Mute.class, target);
        } else {
            until = System.currentTimeMillis() + minutes * 60_000;
            Mute mute = new Mute();
            mute.setId(target);
            mute.setUntil(until);
            mute.setBy(session.id);
            mute.save();
        }
        JsonObject event = new JsonObject();
        event.addProperty("t", "muted");
        event.addProperty("until", until);
        NetHub.toPerson(target, event.toString(), null);
        AuditLog.record(session.id, "admin.mute", target, minutes == 0 ? "Silêncio retirado" : minutes + " min", "");
        return new JsonObject();
    }

    private static JsonObject clear(Session session, JsonObject frame) {
        String chat = Fields.text(frame, "chat");
        boolean valid = NetHub.PUBLIC_GROUP.equals(chat) || Ids.matches(Ids.GROUP, chat) || Ids.matches(Ids.CHANNEL, chat) || isDirect(chat);
        if (!valid) {
            throw new Refusal("Conversa inválida.");
        }
        int removed = MessageStore.clear(List.of(chat));
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.cleared");
        event.addProperty("chat", chat);
        NetHub.toChat(chat, event.toString(), null);
        AuditLog.record(session.id, "admin.clear", chat, removed + " mensagens", "");
        JsonObject answer = new JsonObject();
        answer.addProperty("removed", removed);
        return answer;
    }

    private static boolean isDirect(String chat) {
        if (!chat.startsWith("dm:") || chat.indexOf('+') < 0) {
            return false;
        }
        String a = chat.substring(3, chat.indexOf('+'));
        String b = chat.substring(chat.indexOf('+') + 1);
        return Ids.matches(Ids.PERSON, a) && Ids.matches(Ids.PERSON, b) && a.compareTo(b) <= 0;
    }

    private static JsonObject bans() {
        List<Ban> all = Saveable.query(Ban.class, "SELECT data FROM " + Saveable.tableName(Ban.class)
                + " ORDER BY json_extract(data,'$.at') DESC LIMIT ?", MAX_BANS_LISTED);
        JsonArray list = new JsonArray();
        all.forEach(ban -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", ban.getId());
            entry.addProperty("reason", ban.getReason());
            entry.addProperty("by", ban.getBy());
            entry.addProperty("at", ban.getAt());
            entry.addProperty("address", ban.getAddress() != null);
            list.add(entry);
        });
        JsonObject answer = new JsonObject();
        answer.add("bans", list);
        return answer;
    }

    private static JsonObject stats() {
        MessageStore.Totals totals = MessageStore.measure();
        JsonObject answer = new JsonObject();
        answer.addProperty("messageBytes", totals.bytes());
        answer.addProperty("messageCount", totals.count());
        answer.addProperty("attachmentBytes", AttachmentStore.bytes());
        answer.addProperty("attachmentLimit", AttachmentStore.limit());
        return answer;
    }

    private static JsonObject wipe(Session session, JsonObject frame) {
        if (!WIPE_CONFIRMATION.equals(Fields.text(frame, "confirm"))) {
            throw new Refusal("Para apagar todas as mensagens, confirme digitando APAGAR TUDO.");
        }
        MessageStore.Wipe wipe = MessageStore.wipe();
        if (wipe == null) {
            throw new Refusal("Uma limpeza geral já está em andamento.");
        }
        NetHub.toEveryone("{\"t\":\"chat.wiped\"}");
        AuditLog.record(session.id, "admin.wipe", "", wipe.messages() + " mensagens", "");
        JsonObject answer = new JsonObject();
        answer.addProperty("removed", wipe.messages());
        answer.addProperty("attachments", wipe.attachments());
        return answer;
    }

    private static String target(Session session, JsonObject frame) {
        String target = Fields.text(frame, "id");
        if (!Ids.matches(Ids.PERSON, target)) {
            throw new Refusal("Pessoa inválida.");
        }
        if (target.equals(session.id) || Saveable.exists(Admin.class, target)) {
            throw new Refusal("Não é possível agir sobre um administrador.");
        }
        return target;
    }

    private static String reason(JsonObject frame) {
        return TextRules.truncate(TextRules.clean(Fields.text(frame, "reason")).replace('\n', ' '), MAX_REASON);
    }

    public static JsonObject status(String person) {
        Admin admin = Saveable.findById(Admin.class, person);
        JsonObject status = new JsonObject();
        status.addProperty("admin", admin != null);
        status.addProperty("active", admin != null && admin.isActive());
        return status;
    }

    public static boolean powers(String person) {
        Admin admin = Saveable.findById(Admin.class, person);
        return admin != null && admin.isActive();
    }

    public static long mutedUntil(String person) {
        Mute mute = Saveable.findById(Mute.class, person);
        return mute == null || mute.getUntil() <= System.currentTimeMillis() ? 0 : mute.getUntil();
    }

    static void requireNotMuted(String person) {
        if (mutedUntil(person) > 0) {
            throw new Refusal("Você foi silenciado por um administrador e não pode enviar, editar nem reagir por enquanto.");
        }
    }

    public static boolean banned(String person, String address) {
        if (Saveable.exists(Ban.class, person)) {
            return true;
        }
        return address != null && isPublic(address) && Saveable.findFirstByField(Ban.class, "address", address) != null;
    }

    /* Loopback and private addresses are shared by everyone behind them (the proxy, a test), so they are never banned. */
    static boolean isPublic(String address) {
        if (address == null || !address.matches("[0-9a-fA-F:.]+")) {
            return false;
        }
        try {
            InetAddress parsed = InetAddress.getByName(address);
            return !(parsed.isLoopbackAddress() || parsed.isSiteLocalAddress() || parsed.isLinkLocalAddress() || parsed.isAnyLocalAddress());
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static void forgetOldFailures() {
        FAILURES.sweep();
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
