package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.voice.entities.Group;
import br.com.angatusistemas.voice.utils.Ids;
import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The chat as the server keeps it. Nothing is stored here: every page, send, edit, deletion and reaction is a question to the
 * server, and every change the server spreads is handed to the interface. Only what the interface needs between two
 * answers lives in memory: the unread counters, the last message of each conversation, the HTTP token and the
 * administrator state.
 *
 * @author Angatu Sistemas
 */
public final class ChatService {

    public static final int MAX_TEXT = 4000;
    public static final int MAX_ATTACHMENTS = 10;
    private static final int MAX_PAGE = 100;
    // The length of the preview the server itself sends for the list of conversations.
    private static final int RECENT_TEXT = 80;
    private static final Pattern MENTION = Pattern.compile("<@([0-9a-f]{20})>");
    private static final Set<String> ADMIN_ACTIONS = Set.of("login", "mode", "kick", "ban", "unban", "mute", "clear", "wipe", "bans", "stats");
    private static final Map<String, Unread> UNREAD = new ConcurrentHashMap<>();
    private static final Map<String, Latest> RECENT = new ConcurrentHashMap<>();
    // Orders the last messages heard live against the questions about them.
    private static final AtomicLong CHANGES = new AtomicLong();
    private static final AtomicBoolean REFRESHING = new AtomicBoolean();
    private static final AtomicBoolean STALE = new AtomicBoolean();
    // Notifications read the database, which the network thread must not wait for. One at a time, in order.
    private static final ExecutorService NOTICES = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("av-notices").factory());

    private static volatile String httpToken = "";
    private static volatile Admin admin = new Admin(false, false);
    private static volatile long mutedUntil;

    private ChatService() {
    }

    // A channel is a conversation only for whoever is in its space.
    public static boolean validChat(String chat) {
        return Ids.matches(Ids.CHAT, chat) && (!Ids.matches(Ids.CHANNEL, chat) || SpaceDirectory.channel(chat).isPresent());
    }

    public static boolean validMessageId(String id) {
        return Ids.matches(Ids.MESSAGE, id);
    }

    public static String httpToken() {
        return httpToken;
    }

    public static Admin admin() {
        return admin;
    }

    public static long mutedUntil() {
        return mutedUntil;
    }

    public static Map<String, Unread> unread() {
        return Map.copyOf(UNREAD);
    }

    public static Map<String, Recent> recent() {
        Map<String, Recent> all = HashMap.newHashMap(RECENT.size());
        RECENT.forEach((chat, latest) -> all.put(chat, latest.view()));
        return all;
    }

    /* ---- questions to the server ---- */

    /* One page and, beside it, how far each person received and read this conversation: the ticks are drawn from that. */
    public static JsonObject history(String chat, long before, long after, long around, int limit) {
        JsonObject ask = frame("chat.history");
        ask.addProperty("chat", chat);
        if (before > 0) {
            ask.addProperty("before", before);
        }
        if (after > 0) {
            ask.addProperty("after", after);
        }
        if (around > 0) {
            ask.addProperty("around", around);
        }
        ask.addProperty("limit", Math.clamp(limit, 1, MAX_PAGE));
        JsonObject res = PeerNetwork.request(ask);
        JsonArray messages = new JsonArray();
        for (JsonElement el : res.getAsJsonArray("messages")) {
            messages.add(forInterface(el.getAsJsonObject()));
        }
        JsonObject out = new JsonObject();
        out.add("messages", messages);
        out.add("receipts", res.has("receipts") && res.get("receipts").isJsonArray() ? res.getAsJsonArray("receipts") : new JsonArray());
        return out;
    }

    public static JsonObject send(String chat, String text, String nonce, String replyTo, List<String> attachments) {
        JsonObject ask = frame("chat.send");
        ask.addProperty("chat", chat);
        ask.addProperty("text", text);
        ask.addProperty("nonce", nonce);
        if (replyTo != null && !replyTo.isBlank()) {
            ask.addProperty("replyTo", replyTo);
        }
        JsonArray files = new JsonArray();
        attachments.forEach(files::add);
        ask.add("attachments", files);
        return forInterface(PeerNetwork.request(ask).getAsJsonObject("message"));
    }

    public static JsonObject edit(String id, String text) {
        JsonObject ask = frame("chat.edit");
        ask.addProperty("id", id);
        ask.addProperty("text", text);
        return forInterface(PeerNetwork.request(ask).getAsJsonObject("message"));
    }

    public static void delete(String id) {
        JsonObject ask = frame("chat.delete");
        ask.addProperty("id", id);
        PeerNetwork.request(ask);
    }

    public static JsonObject react(String id, String emoji, boolean on) {
        JsonObject ask = frame("chat.react");
        ask.addProperty("id", id);
        ask.addProperty("emoji", emoji);
        ask.addProperty("on", on);
        return forInterface(PeerNetwork.request(ask).getAsJsonObject("message"));
    }

    public static JsonObject pin(String id, boolean on) {
        JsonObject ask = frame("chat.pin");
        ask.addProperty("id", id);
        ask.addProperty("on", on);
        return forInterface(PeerNetwork.request(ask).getAsJsonObject("message"));
    }

    public static JsonObject replaceFile(String id, String file, String with) {
        JsonObject ask = frame("chat.replaceFile");
        ask.addProperty("id", id);
        ask.addProperty("file", file);
        ask.addProperty("with", with);
        return forInterface(PeerNetwork.request(ask).getAsJsonObject("message"));
    }

    public static JsonArray pins(String chat) {
        JsonObject ask = frame("chat.pins");
        ask.addProperty("chat", chat);
        JsonArray out = new JsonArray();
        for (JsonElement el : PeerNetwork.request(ask).getAsJsonArray("messages")) {
            out.add(forInterface(el.getAsJsonObject()));
        }
        return out;
    }

    public static void read(String chat, long seq) {
        UNREAD.remove(chat);
        JsonObject tell = frame("chat.read");
        tell.addProperty("chat", chat);
        tell.addProperty("seq", seq);
        PeerNetwork.tell(tell);
    }

    public static void typing(String chat) {
        JsonObject tell = frame("chat.typing");
        tell.addProperty("chat", chat);
        PeerNetwork.tell(tell);
    }

    /* Only the listed actions travel, with only their own fields: the server decides whether this person may use them. */
    public static JsonObject admin(String action, JsonObject body) {
        if (!ADMIN_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("unknown admin action");
        }
        JsonObject ask = frame("admin." + action);
        for (String field : List.of("password", "active", "id", "reason", "minutes", "chat", "confirm")) {
            if (body.has(field) && body.get(field).isJsonPrimitive()) {
                ask.add(field, body.get(field));
            }
        }
        JsonObject res = PeerNetwork.request(ask);
        if (res.has("admin") && res.get("admin").isJsonObject()) {
            applyAdmin(res.getAsJsonObject("admin"));
        }
        res.remove("t");
        res.remove("r");
        res.remove("ok");
        return res;
    }

    /* ---- what the server spreads ---- */

    static void onWelcome(JsonObject welcome) {
        httpToken = Json.text(welcome, "http");
        mutedUntil = welcome.has("mutedUntil") ? welcome.get("mutedUntil").getAsLong() : 0;
        if (welcome.has("admin") && welcome.get("admin").isJsonObject()) {
            applyAdmin(welcome.getAsJsonObject("admin"));
        }
        refresh();
    }

    // Conversations that stopped existing for this person: channels of a space left or deleted.
    static void forget(Collection<String> chats) {
        chats.forEach(chat -> {
            UNREAD.remove(chat);
            RECENT.remove(chat);
        });
    }

    /* Asks for the counters and the last messages again. Several reasons arriving together make one more question, not one
       each. */
    private static void refresh() {
        if (!REFRESHING.compareAndSet(false, true)) {
            STALE.set(true);
            return;
        }
        long asked = CHANGES.get();
        PeerNetwork.ask(frame("chat.unread"), answer -> applyUnread(answer, asked), () -> {
            REFRESHING.set(false);
            if (STALE.getAndSet(false)) {
                refresh();
            }
        });
    }

    private static void applyUnread(JsonObject answer, long asked) {
        JsonObject chats = Json.object(answer, "chats");
        if (chats == null) {
            return;
        }
        Map<String, Unread> fresh = new HashMap<>();
        Map<String, Latest> latest = new HashMap<>();
        Map<String, String> writers = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : chats.entrySet()) {
            JsonObject u = entry.getValue().getAsJsonObject();
            String chat = forInterface(entry.getKey());
            int count = (int) Json.number(u, "count");
            int mentions = (int) Json.number(u, "mentions");
            if (count > 0 || mentions > 0) {
                fresh.put(chat, new Unread(count, mentions));
            }
            JsonObject last = Json.object(u, "last");
            if (last != null) {
                latest.put(chat, new Latest("", Json.number(u, "lastSeq"), 0, new Recent(Json.text(last, "from"), Json.text(last, "name"),
                        Json.text(last, "text"), Json.number(last, "ts"), (int) Json.number(last, "attachments"))));
                if (chat.equals("dm:" + Json.text(last, "from"))) {
                    writers.put(Json.text(last, "from"), Json.text(last, "name"));
                }
            }
        }
        UNREAD.clear();
        UNREAD.putAll(fresh);
        // What was heard after the question was sent is newer than its answer and stays.
        RECENT.entrySet().removeIf(entry -> !latest.containsKey(entry.getKey()) && entry.getValue().heard() <= asked);
        latest.forEach((chat, last) -> RECENT.merge(chat, last, (held, told) -> held.seq() > told.seq() ? held : told));
        LiveHub.emit("chat.unread", Map.of("chats", unread(), "recent", recent()));
        if (!writers.isEmpty()) {
            NOTICES.execute(() -> guarded(() -> writers.forEach(PeerNetwork::rememberSender)));
        }
    }

    static void onServerFrame(JsonObject frame) {
        switch (Json.text(frame, "t")) {
            case "chat.new" -> onNew(frame.getAsJsonObject("message"));
            case "chat.update" -> onUpdate(frame.getAsJsonObject("message"));
            case "chat.delete" -> onDelete(Json.text(frame, "id"), forInterface(Json.text(frame, "chat")));
            case "chat.cleared" -> {
                String chat = forInterface(Json.text(frame, "chat"));
                forget(List.of(chat));
                LiveHub.emit("chat.cleared", Map.of("chat", chat));
            }
            case "chat.read" -> {
                String chat = forInterface(Json.text(frame, "chat"));
                UNREAD.remove(chat);
                LiveHub.emit("chat.read", Map.of("chat", chat, "seq", frame.get("seq").getAsLong()));
            }
            case "chat.receipts" -> LiveHub.emit("chat.receipts", Map.of("chat", forInterface(Json.text(frame, "chat")),
                    "receipts", frame.has("receipts") && frame.get("receipts").isJsonArray() ? frame.getAsJsonArray("receipts") : new JsonArray()));
            case "chat.wiped" -> {
                UNREAD.clear();
                RECENT.clear();
                LiveHub.emit("chat.wiped", Map.of());
            }
            case "chat.typing" -> LiveHub.emit("chat.typing", Map.of("chat", forInterface(Json.text(frame, "chat")),
                    "from", Json.text(frame, "from"), "name", IdentityService.clean(Json.text(frame, "name"))));
            case "admin" -> applyAdmin(frame);
            case "muted" -> {
                mutedUntil = frame.has("until") ? frame.get("until").getAsLong() : 0;
                LiveHub.emit("chat.muted", Map.of("until", mutedUntil));
            }
            default -> { }
        }
    }

    private static void onNew(JsonObject message) {
        JsonObject view = forInterface(message);
        String chat = Json.text(view, "chat");
        boolean mine = view.get("mine").getAsBoolean();
        boolean mentioned = !mine && mentionsMe(view);
        if (!mine) {
            UNREAD.merge(chat, new Unread(1, mentioned ? 1 : 0), (a, b) -> new Unread(a.count() + 1, a.mentions() + b.mentions()));
        }
        Latest latest = latest(view);
        RECENT.merge(chat, latest, (held, told) -> held.seq() > told.seq() ? held : told);
        LiveHub.emit("chat.new", view);
        if (!mine) {
            NOTICES.execute(() -> guarded(() -> announce(view, chat, mentioned)));
        }
    }

    private static void onUpdate(JsonObject message) {
        JsonObject view = forInterface(message);
        Latest changed = latest(view);
        RECENT.computeIfPresent(Json.text(view, "chat"), (chat, held) -> held.seq() == changed.seq() ? changed : held);
        LiveHub.emit("chat.update", view);
    }

    // When the last message goes, only the server knows which one is last now.
    private static void onDelete(String id, String chat) {
        Latest held = RECENT.get(chat);
        // An entry from the server's summary carries no id, so any deletion there is worth asking about.
        boolean wasLast = held != null && (held.id().isEmpty() || held.id().equals(id)) && RECENT.remove(chat, held);
        LiveHub.emit("chat.delete", Map.of("id", id, "chat", chat));
        if (wasLast) {
            refresh();
        }
    }

    private static Latest latest(JsonObject view) {
        String text = Json.text(view, "text");
        if (text.length() > RECENT_TEXT) {
            // Never cut between the two halves of one symbol.
            text = text.substring(0, Character.isHighSurrogate(text.charAt(RECENT_TEXT - 1)) ? RECENT_TEXT - 1 : RECENT_TEXT);
        }
        return new Latest(Json.text(view, "id"), Json.number(view, "seq"), CHANGES.incrementAndGet(), new Recent(Json.text(view, "from"),
                Json.text(view, "name"), text, Json.number(view, "ts"), Json.array(view, "attachments").size()));
    }

    private static void guarded(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            Console.error("notification failed", e);
        }
    }

    private static void announce(JsonObject view, String chat, boolean mentioned) {
        String sender = IdentityService.clean(Json.text(view, "name"));
        boolean direct = chat.startsWith("dm:");
        if (direct) {
            PeerNetwork.rememberSender(Json.text(view, "from"), sender);
        }
        var channel = SpaceDirectory.channel(chat);
        String space = channel.map(found -> found.space().id()).orElse("");
        if (!Notifications.allows(chat, space, mentioned)) {
            return;
        }
        String body = readable(Json.text(view, "text"));
        if (body.isEmpty() && !Json.array(view, "attachments").isEmpty()) {
            body = "Enviou um anexo.";
        }
        String preview = !SettingsService.flag("privacy.preview") ? "Nova mensagem" : body.length() > 120 ? body.substring(0, 120) + "…" : body;
        String title;
        String line;
        if (channel.isPresent()) {
            title = "#" + channel.get().name() + " (" + channel.get().space().name() + ")";
            line = sender + (mentioned ? " mencionou você: " : ": ") + preview;
        } else {
            title = direct ? sender : sender + " em " + groupTitle(chat);
            line = mentioned ? "Mencionou você: " + preview : preview;
        }
        Notifications.message(chat, title, line, direct || mentioned);
    }

    private static String groupTitle(String chat) {
        Group group = Ids.matches(Ids.CHANNEL, chat) ? null : GroupService.find(chat);
        return group == null ? "um grupo" : "#" + group.getName();
    }

    private static boolean mentionsMe(JsonObject view) {
        String me = PeerNetwork.me().id();
        if (!view.has("mentions") || !view.get("mentions").isJsonArray()) {
            return false;
        }
        for (JsonElement el : view.getAsJsonArray("mentions")) {
            if (me.equals(el.getAsString())) {
                return true;
            }
        }
        return false;
    }

    /* Mentions travel as ids; a notification shows names, all of those not in memory read at once. */
    private static String readable(String text) {
        Set<String> unknown = new LinkedHashSet<>();
        Map<String, String> names = new HashMap<>();
        IdentityService.Self me = PeerNetwork.me();
        names.put(me.id(), me.name());
        Matcher found = MENTION.matcher(text);
        while (found.find()) {
            String id = found.group(1);
            if (!names.containsKey(id)) {
                PeerNetwork.onlineName(id).ifPresentOrElse(name -> names.put(id, name), () -> unknown.add(id));
            }
        }
        PeerNetwork.stored(unknown).values().forEach(peer -> names.put(peer.getId(), peer.getName()));
        return MENTION.matcher(text)
                .replaceAll(m -> Matcher.quoteReplacement("@" + names.getOrDefault(m.group(1), "alguém")))
                .strip();
    }

    private static void applyAdmin(JsonObject state) {
        admin = new Admin(state.has("admin") && state.get("admin").getAsBoolean(), state.has("active") && state.get("active").getAsBoolean());
        LiveHub.emit("admin", admin);
    }

    /* The server names a direct conversation by both people; the interface names it by the other one. */
    static JsonObject forInterface(JsonObject message) {
        JsonObject view = message.deepCopy();
        view.addProperty("chat", forInterface(Json.text(message, "chat")));
        view.addProperty("mine", PeerNetwork.me().id().equals(Json.text(message, "from")));
        return view;
    }

    /* A direct conversation between two other people, which only a report can mention, keeps both names. */
    static String forInterface(String chat) {
        if (!chat.startsWith("dm:") || !chat.contains("+")) {
            return chat;
        }
        String me = PeerNetwork.me().id();
        String[] pair = chat.substring(3).split("\\+", 2);
        if (pair[0].equals(me)) {
            return "dm:" + pair[1];
        }
        return pair[1].equals(me) ? "dm:" + pair[0] : chat;
    }

    // A report about a message names its conversation the way the interface does, and says whether the message is mine.
    static JsonObject reportForInterface(JsonObject report) {
        JsonObject view = report.deepCopy();
        if (view.has("chat")) {
            view.addProperty("chat", forInterface(Json.text(report, "chat")));
            view.addProperty("mine", PeerNetwork.me().id().equals(Json.text(report, "person")));
        }
        return view;
    }

    private static JsonObject frame(String type) {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", type);
        return frame;
    }

    public record Unread(int count, int mentions) {
    }

    public record Recent(String from, String name, String text, long ts, int attachments) {
    }

    private record Latest(String id, long seq, long heard, Recent view) {
    }

    public record Admin(boolean admin, boolean active) {
    }
}
