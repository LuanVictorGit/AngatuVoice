package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.lib.javalin.IP;
import br.com.angatusistemas.voicerelay.entities.GroupRecord;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import br.com.angatusistemas.voicerelay.utils.TokenBuckets;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import io.javalin.http.Context;
import io.javalin.http.ForbiddenResponse;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.websocket.WsConfig;
import io.javalin.websocket.WsContext;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Who is online and on which devices, and getting frames to them. Requests are answered by the services they name; call
 * signalling is passed along as it came to the person's most recent connection, and every app still checks the signature
 * on what it receives. Someone invisible is shown to nobody else.
 *
 * @author Angatu Sistemas
 */
public final class NetHub {

    public static final String PUBLIC_GROUP = "publico";
    public static final int CLOSE_REFUSED = 4403;
    public static final int CLOSE_REPLACED = 4409;
    public static final int CLOSE_KICKED = 4410;
    public static final int CLOSE_FLOOD = 4429;

    private static final String TURN_HOST = "voice.angatusistemas.com.br";
    private static final Pattern TOKEN = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DEVICE = Pattern.compile("[0-9a-f]{16}");
    private static final int MAX_SESSIONS = 512;
    // One office or home behind one address is a handful of people; the tests open many more from loopback, hence the property.
    private static final int MAX_CONNECTIONS_PER_ADDRESS = Integer.getInteger("angatu.max.per.address", 32);
    private static final int MAX_GROUPS = 64;
    private static final int MAX_TEXT_BYTES = 128 * 1024;
    private static final int MAX_REQUEST_ID = 64;
    private static final int MAX_LISTED_ROOMS = 128;
    private static final JsonPrimitive LEFT = new JsonPrimitive(false);
    private static final long HELLO_TIMEOUT_MS = 10_000;
    private static final long PING_SECONDS = 25;
    private static final long IDLE_SECONDS = 90;
    // A dropped socket usually comes straight back: nobody sees that person leave unless they stay gone.
    private static final long OFFLINE_GRACE_MS = Long.getLong("angatu.offline.grace", 12_000);
    private static final long TURN_TTL_SECONDS = 7 * 86_400;

    // Each person's connections, oldest first, as immutable lists replaced whole so readers never see a half-made change.
    private static final Map<String, List<Session>> PEOPLE = new ConcurrentHashMap<>();
    private static final Map<String, Session> BY_SOCKET = new ConcurrentHashMap<>();
    private static final Map<String, Session> BY_HTTP = new ConcurrentHashMap<>();
    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();
    private static final Map<String, Integer> CONNECTIONS = new ConcurrentHashMap<>();
    private static final Set<String> WRITE_REQUESTS = Set.of("chat.send", "chat.edit", "chat.delete", "chat.react", "chat.pin",
            "chat.replaceFile", "chat.forward", "space.create", "space.update", "space.media", "space.delete", "space.invite.reset",
            "space.join", "space.leave", "space.transfer", "space.kick", "space.ban", "space.unban", "space.mute", "channel.create",
            "channel.update", "channel.delete", "channel.reorder", "role.create", "role.update", "role.delete", "role.reorder",
            "member.roles", "member.nick", "profile.set", "report.create");
    // Reads that cost more than a page of messages.
    private static final Set<String> BOUNDED_READS = Set.of("chat.unread", "chat.pins", "space.list", "space.invite", "space.preview",
            "space.members", "space.bans", "space.audit", "profile.get", "profile.many");
    // Frames an app sends on its own, to everyone: from someone invisible they would give them away.
    private static final Set<String> PRESENCE_CHATTER = Set.of("rtt", "profile", "profile?");
    private static final TokenBuckets WRITES = new TokenBuckets(30, 3);
    private static final TokenBuckets READS = new TokenBuckets(60, 10);
    // A fixed set of locks shared by everyone: enough that people rarely wait for each other, and nothing to clean up.
    private static final ReentrantLock[] PRESENCE = Stream.generate(ReentrantLock::new).limit(64).toArray(ReentrantLock[]::new);

    private NetHub() {
    }

    private static ReentrantLock presenceTurn(String person) {
        return PRESENCE[Math.floorMod(person.hashCode(), PRESENCE.length)];
    }

    public static void accept(WsConfig ws) {
        ws.onConnect(NetHub::onConnect);
        ws.onMessage(ctx -> onText(ctx, ctx.message()));
        ws.onClose(NetHub::onGone);
        ws.onError(NetHub::onGone);
    }

    public static int onlineCount() {
        return PEOPLE.size();
    }

    static int sessionCount() {
        return BY_SOCKET.size();
    }

    static void sweep() {
        WRITES.sweep();
        READS.sweep();
    }

    private static void onConnect(WsContext ctx) {
        String address = StreamHub.clientAddress(ctx);
        if (IpBlocklist.isBlocked(address)) {
            ctx.closeSession(CLOSE_REFUSED, "refused");
            return;
        }
        ctx.attribute("address", address);
        if (CONNECTIONS.merge(address, 1, Integer::sum) > MAX_CONNECTIONS_PER_ADDRESS || BY_SOCKET.size() >= MAX_SESSIONS) {
            ctx.closeSession(CLOSE_FLOOD, "too many connections");
            return;
        }
        ctx.session.setMaxTextMessageSize(MAX_TEXT_BYTES);
        ctx.session.setIdleTimeout(Duration.ofSeconds(IDLE_SECONDS));
        ctx.enableAutomaticPings(PING_SECONDS, TimeUnit.SECONDS);
        String challenge = Base64.getEncoder().encodeToString(Ids.randomBytes(32));
        PENDING.put(ctx.sessionId(), new Pending(challenge));
        JsonObject hello = new JsonObject();
        hello.addProperty("t", "challenge");
        hello.addProperty("n", challenge);
        ctx.send(hello.toString());
        Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(HELLO_TIMEOUT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (PENDING.remove(ctx.sessionId()) != null && ctx.session.isOpen()) {
                ctx.closeSession(CLOSE_REFUSED, "no hello");
            }
        });
    }

    private static void onText(WsContext ctx, String text) {
        JsonObject frame;
        try {
            frame = GsonAPI.get().fromJson(text, JsonObject.class);
        } catch (JsonParseException e) {
            return;
        }
        if (frame == null || !frame.has("t")) {
            return;
        }
        Session session = BY_SOCKET.get(ctx.sessionId());
        if (session == null) {
            authenticate(ctx, frame);
        } else if (session.allow()) {
            dispatch(session, frame);
        } else {
            ctx.closeSession(CLOSE_FLOOD, "too many frames");
        }
    }

    private static void authenticate(WsContext ctx, JsonObject frame) {
        Pending pending = PENDING.remove(ctx.sessionId());
        if (pending == null || !"hello".equals(Fields.text(frame, "t"))) {
            ctx.closeSession(CLOSE_REFUSED, "bad hello");
            return;
        }
        byte[] pub;
        try {
            pub = Base64.getDecoder().decode(Fields.text(frame, "pub"));
            String signed = "AV3|auth|" + pending.challenge;
            if (pub.length != 44 || !verify(pub, signed.getBytes(StandardCharsets.UTF_8), Base64.getDecoder().decode(Fields.text(frame, "sig")))) {
                ctx.closeSession(CLOSE_REFUSED, "bad signature");
                return;
            }
        } catch (IllegalArgumentException e) {
            ctx.closeSession(CLOSE_REFUSED, "bad key");
            return;
        }
        String id = fingerprint(pub);
        String address = ctx.attribute("address");
        if (AdminService.banned(id, address)) {
            ctx.send("{\"t\":\"banned\"}");
            ctx.closeSession(CLOSE_REFUSED, "banned");
            return;
        }
        int proto = (int) Fields.number(frame, "proto", 1);
        String device = Ids.matches(DEVICE, Fields.text(frame, "device")) ? Fields.text(frame, "device") : "";
        String http = proto >= 2 ? Ids.randomHex(32) : null;
        Session session = new Session(ctx, id, Fields.text(frame, "pub"), device, proto, address, http,
                TextRules.name(Fields.text(frame, "name")));
        session.groups.addAll(provenGroups(frame));
        List<Session> replaced = new ArrayList<>();
        // One change of presence at a time for each person: two devices arriving or leaving together cannot cross.
        ReentrantLock turn = presenceTurn(id);
        turn.lock();
        try {
            join(session, replaced);
        } finally {
            turn.unlock();
        }
        for (Session old : replaced) {
            forget(old);
            if (old.open()) {
                old.ctx.closeSession(CLOSE_REPLACED, "connected elsewhere");
            }
        }
        Console.log("%s connected, version %s, proto %d, %d online", id.substring(0, 8), TextRules.name(Fields.text(frame, "version")), proto,
                PEOPLE.size());
    }

    /* Nothing is sent while the database's single write turn is held: with hundreds online, every message would wait. */
    private static void join(Session session, List<Session> replaced) {
        // Stored first, so whoever hears that the person arrived can already read their profile.
        ProfileService.arrive(session.id, session.name);
        boolean[] first = new boolean[1];
        // One transaction: no change of membership can slip between reading the channels and being listed as online.
        Profile profile = Saveable.computeInTransaction(() -> {
            Profile stored = Saveable.findById(Profile.class, session.id);
            session.look = ProfileService.look(stored);
            SpaceSync.seatAll(session);
            PEOPLE.compute(session.id, (key, list) -> {
                List<Session> next = new ArrayList<>();
                first[0] = list == null || list.isEmpty();
                if (list != null) {
                    for (Session old : list) {
                        (old.device.equals(session.device) ? replaced : next).add(old);
                    }
                }
                next.add(session);
                return List.copyOf(next);
            });
            return stored;
        });
        BY_SOCKET.put(session.ctx.sessionId(), session);
        if (session.http != null) {
            BY_HTTP.put(session.http, session);
        }
        JsonObject welcome = welcome(session, profile);
        SpaceSync.welcome(session, welcome);
        if (first[0]) {
            broadcastPresence(session);
        } else {
            announceChange(session);
        }
    }

    private static JsonObject welcome(Session session, Profile profile) {
        JsonArray peers = new JsonArray();
        for (String other : PEOPLE.keySet()) {
            Session latest = latest(other);
            if (!other.equals(session.id) && latest != null && !latest.invisible()) {
                peers.add(presence(latest, session));
            }
        }
        JsonObject welcome = new JsonObject();
        welcome.addProperty("t", "welcome");
        welcome.addProperty("id", session.id);
        welcome.add("peers", peers);
        JsonObject turn = turnCredentials(session.id);
        if (turn != null) {
            welcome.add("turn", turn);
        }
        if (session.modern()) {
            welcome.addProperty("proto", 2);
            welcome.addProperty("http", session.http);
            welcome.add("admin", AdminService.status(session.id));
            welcome.addProperty("mutedUntil", AdminService.mutedUntil(session.id));
            welcome.add("profile", ProfileService.view(profile, true));
            welcome.add("server", Settings.publicView());
        }
        return welcome;
    }

    /* The standard short-lived TURN credential: the TURN server recomputes this from the same secret, so nothing is stored. */
    private static JsonObject turnCredentials(String id) {
        String secret = System.getenv("TURN_SECRET");
        if (secret == null || secret.isBlank()) {
            return null;
        }
        String username = (System.currentTimeMillis() / 1000 + TURN_TTL_SECONDS) + ":" + id;
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            JsonArray urls = new JsonArray();
            urls.add("turn:" + TURN_HOST + ":3479?transport=udp");
            urls.add("turn:" + TURN_HOST + ":3479?transport=tcp");
            JsonObject turn = new JsonObject();
            turn.add("urls", urls);
            turn.addProperty("username", username);
            turn.addProperty("credential", Base64.getEncoder().encodeToString(mac.doFinal(username.getBytes(StandardCharsets.UTF_8))));
            return turn;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // Only private groups are proved this way: a space channel is reached through membership alone.
    private static Set<String> provenGroups(JsonObject frame) {
        Set<String> groups = new HashSet<>();
        groups.add(PUBLIC_GROUP);
        if (!frame.has("groups") || !frame.get("groups").isJsonArray()) {
            return groups;
        }
        int seen = 0;
        for (JsonElement el : frame.getAsJsonArray("groups")) {
            if (++seen > MAX_GROUPS || !el.isJsonObject()) {
                break;
            }
            String id = Fields.text(el.getAsJsonObject(), "id");
            String token = Fields.text(el.getAsJsonObject(), "token");
            if (!Ids.matches(Ids.GROUP, id) || !TOKEN.matcher(token).matches()) {
                continue;
            }
            GroupRecord record = Saveable.findById(GroupRecord.class, id);
            if (record == null) {
                record = new GroupRecord();
                record.setId(id);
                record.setToken(token);
                record.save();
                groups.add(id);
            } else if (MessageDigest.isEqual(record.getToken().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
                groups.add(id);
            }
        }
        return groups;
    }

    private static void dispatch(Session session, JsonObject frame) {
        String type = Fields.text(frame, "t");
        if (type.indexOf('.') > 0) {
            request(session, type, frame);
            return;
        }
        switch (type) {
            case "route" -> route(session, frame);
            case "msg" -> ChatService.legacyMessage(session, frame);
            case "sync" -> ChatService.legacySync(session, frame);
            case "groups" -> {
                Set<String> proven = provenGroups(frame);
                Set<String> gained = new HashSet<>(proven);
                gained.removeAll(session.groups);
                session.groups.retainAll(proven);
                session.groups.addAll(proven);
                // Before the others hear of this one: whatever they answer must find their groups already known here.
                if (!gained.isEmpty()) {
                    showGroupMates(session, gained);
                }
                announceChange(session);
            }
            case "name" -> {
                session.name = TextRules.name(Fields.text(frame, "name"));
                ProfileService.rename(session.id, session.name);
                announceChange(session);
            }
            case "away" -> setAway(session, Fields.flag(frame, "on"));
            case "ping" -> {
                JsonObject pong = new JsonObject();
                pong.addProperty("t", "pong");
                pong.add("n", frame.get("n"));
                session.send(pong.toString());
            }
            case "bye" -> {
                session.saidBye = true;
                session.ctx.closeSession();
            }
            default -> { }
        }
    }

    /* Every request is answered with the same shape, and a refusal carries the Portuguese text the app shows as it is. */
    private static void request(Session session, String type, JsonObject frame) {
        if (!session.modern()) {
            return;
        }
        String r = TextRules.truncate(Fields.text(frame, "r"), MAX_REQUEST_ID);
        JsonObject answer;
        try {
            if (WRITE_REQUESTS.contains(type) && !WRITES.take(session.id) || BOUNDED_READS.contains(type) && !READS.take(session.id)) {
                throw new Refusal("Muitas ações em pouco tempo. Espere alguns segundos e tente de novo.");
            }
            answer = answer(session, type, frame);
        } catch (Refusal refusal) {
            answer = failure(refusal.getMessage());
        } catch (RuntimeException e) {
            Console.error("Request " + type + " from " + session.id.substring(0, 8) + " failed: " + e);
            answer = failure("Não foi possível concluir o pedido. Tente de novo.");
        }
        if (answer == null || r.isEmpty()) {
            return;
        }
        JsonObject res = new JsonObject();
        res.addProperty("t", "res");
        res.addProperty("r", r);
        if (!answer.has("ok")) {
            res.addProperty("ok", true);
        }
        answer.entrySet().forEach(entry -> res.add(entry.getKey(), entry.getValue()));
        session.send(res.toString());
    }

    private static JsonObject answer(Session session, String type, JsonObject frame) {
        return switch (type.substring(0, type.indexOf('.'))) {
            case "chat" -> ChatService.handle(session, type, frame);
            case "admin" -> AdminService.handle(session, type, frame);
            case "space" -> SpaceService.handle(session, type, frame);
            case "channel" -> ChannelService.handle(session, type, frame);
            case "role" -> RoleService.handle(session, type, frame);
            case "member" -> "member.roles".equals(type) ? RoleService.handle(session, type, frame) : SpaceService.handle(session, type, frame);
            case "profile" -> ProfileService.handle(session, type, frame);
            case "report" -> ReportService.handle(session, type, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    private static JsonObject failure(String message) {
        JsonObject failure = new JsonObject();
        failure.addProperty("ok", false);
        failure.addProperty("error", message);
        return failure;
    }

    /* Signalling is passed along as it came. Two things are checked: a space channel is only reached by its members, and
       only those allowed to connect start or negotiate its call; and someone invisible sends nothing that says so. */
    private static void route(Session from, JsonObject frame) {
        String to = Fields.text(frame, "to");
        JsonElement payload = frame.get("f");
        if (payload == null || !payload.isJsonObject()) {
            return;
        }
        JsonObject f = payload.getAsJsonObject();
        String kind = Fields.text(f, "t");
        if (from.invisible() && PRESENCE_CHATTER.contains(kind)) {
            return;
        }
        // Only a plain false leaves a call: apps up to 2.4.0 also read "true" written as text, or inside a list, as joining.
        boolean joining = "sig".equals(kind) || "call".equals(kind) && f.has("joined") && !LEFT.equals(f.get("joined"));
        String room = Fields.text(f, "room");
        if (!mayUse(from, room, joining) || !mayUse(from, to, joining)) {
            return;
        }
        Outgoing outgoing = Outgoing.of(from, f);
        if (Ids.matches(Ids.PERSON, to)) {
            Session target = latest(to);
            if (target != null) {
                deliver(target, room, outgoing);
            }
        } else if ("*".equals(to) || from.groups.contains(to) || from.channels.containsKey(to)) {
            for (String person : PEOPLE.keySet()) {
                Session target = latest(person);
                if (target != null && !person.equals(from.id) && ("*".equals(to) || target.canRead(to))) {
                    deliver(target, room, outgoing);
                }
            }
        }
    }

    private static boolean mayUse(Session from, String chat, boolean joining) {
        if (!Ids.matches(Ids.CHANNEL, chat)) {
            return true;
        }
        return joining ? from.mayTalk(chat) : from.canRead(chat);
    }

    private static void deliver(Session target, String room, Outgoing outgoing) {
        if (!Ids.matches(Ids.CHANNEL, room) || target.canRead(room)) {
            target.send(outgoing.seenBy(target));
        }
    }

    static JsonObject envelope(String from, JsonElement payload, long seq) {
        JsonObject out = new JsonObject();
        out.addProperty("t", "route");
        out.addProperty("from", from);
        if (seq > 0) {
            out.addProperty("seq", seq);
        }
        out.add("f", payload);
        return out;
    }

    /* Every open connection that may read the chat, legacy ones included: callers decide what each kind receives. */
    static void forEachMember(String chat, Consumer<Session> action) {
        if (chat.startsWith("dm:")) {
            int plus = chat.indexOf('+');
            if (plus < 0) {
                return;
            }
            String a = chat.substring(3, plus);
            String b = chat.substring(plus + 1);
            sessionsOf(a).stream().filter(Session::open).forEach(action);
            if (!a.equals(b)) {
                sessionsOf(b).stream().filter(Session::open).forEach(action);
            }
            return;
        }
        forEachSession(session -> {
            if (session.open() && session.canRead(chat)) {
                action.accept(session);
            }
        });
    }

    static void forEachSession(Consumer<Session> action) {
        for (List<Session> sessions : PEOPLE.values()) {
            sessions.forEach(action);
        }
    }

    static void toChat(String chat, String json, String exceptPerson) {
        forEachMember(chat, session -> {
            if (session.modern() && !session.id.equals(exceptPerson)) {
                session.send(json);
            }
        });
    }

    static void toEveryone(String json) {
        forEachSession(session -> {
            if (session.modern()) {
                session.send(json);
            }
        });
    }

    static void toPerson(String person, String json, Session except) {
        for (Session session : sessionsOf(person)) {
            if (session != except && session.modern()) {
                session.send(json);
            }
        }
    }

    static List<Session> sessionsOf(String person) {
        return PEOPLE.getOrDefault(person, List.of());
    }

    static Session latest(String person) {
        List<Session> sessions = sessionsOf(person);
        for (int i = sessions.size() - 1; i >= 0; i--) {
            if (sessions.get(i).open()) {
                return sessions.get(i);
            }
        }
        return null;
    }

    // Online as far as anyone else may know.
    static boolean visible(String person) {
        Session session = latest(person);
        return session != null && !session.invisible();
    }

    /* Ends every connection of a person at once, telling each why first; nobody waits out the grace to see them gone. */
    static void dismiss(String person, String notice, int code, String reason) {
        for (Session session : sessionsOf(person)) {
            session.saidBye = true;
            session.send(notice);
            if (session.open()) {
                session.ctx.closeSession(code, reason);
            }
        }
    }

    /* The gate of the relay's HTTP routes: the token a live protocol-2 connection received in its welcome, never in the URL. */
    public static Session httpSession(Context ctx) {
        if (IpBlocklist.isBlocked(IP.get(ctx))) {
            throw new ForbiddenResponse("Acesso recusado pelo servidor.");
        }
        String token = ctx.header("X-AV-Token");
        Session session = token == null || !TOKEN.matcher(token).matches() ? null : BY_HTTP.get(token);
        if (session == null || !session.open()) {
            throw new UnauthorizedResponse("Sua conexão com o servidor expirou. Aguarde o app reconectar.");
        }
        return session;
    }

    private static void onGone(WsContext ctx) {
        String address = ctx.attribute("address");
        if (address != null && ctx.attribute("counted") == null) {
            ctx.attribute("counted", Boolean.TRUE);
            CONNECTIONS.computeIfPresent(address, (a, count) -> count <= 1 ? null : count - 1);
        }
        PENDING.remove(ctx.sessionId());
        Session session = BY_SOCKET.get(ctx.sessionId());
        if (session == null) {
            return;
        }
        forget(session);
        Thread.startVirtualThread(() -> {
            if (!session.saidBye) {
                try {
                    Thread.sleep(OFFLINE_GRACE_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            ReentrantLock turn = presenceTurn(session.id);
            turn.lock();
            try {
                leave(session);
            } finally {
                turn.unlock();
            }
        });
    }

    private static void forget(Session session) {
        BY_SOCKET.remove(session.ctx.sessionId(), session);
        if (session.http != null) {
            BY_HTTP.remove(session.http, session);
        }
    }

    /* Someone online whose computers have all gone unused shows as away. The change counts against the same budget as a
       message, since every one of them is announced to everybody. */
    private static void setAway(Session session, boolean away) {
        if (session.away == away || !WRITES.take(session.id)) {
            return;
        }
        ReentrantLock turn = presenceTurn(session.id);
        turn.lock();
        try {
            boolean before = away(session.id);
            session.away = away;
            announceAway(session.id, before);
        } finally {
            turn.unlock();
        }
    }

    // With the person's turn held: the others hear of it only when how the person seems actually changed.
    private static void announceAway(String person, boolean before) {
        Session latest = latest(person);
        if (latest != null && before != away(person) && "online".equals(latest.look.status())) {
            announceChange(latest);
        }
    }

    static boolean away(String person) {
        boolean any = false;
        for (Session session : sessionsOf(person)) {
            if (session.open()) {
                if (!session.away) {
                    return false;
                }
                any = true;
            }
        }
        return any;
    }

    // What others are told: the chosen status, except that someone online and away from every computer seems idle.
    static String shownStatus(String person, String chosen) {
        return "online".equals(chosen) && away(person) ? "idle" : chosen;
    }

    private static void leave(Session session) {
        boolean[] last = new boolean[1];
        PEOPLE.computeIfPresent(session.id, (key, list) -> {
            if (!list.contains(session)) {
                return list;
            }
            List<Session> next = new ArrayList<>(list);
            next.remove(session);
            last[0] = next.isEmpty();
            return next.isEmpty() ? null : List.copyOf(next);
        });
        if (last[0]) {
            if (!session.invisible()) {
                ProfileService.depart(session.id);
                everyoneBut(session.id, offline(session.id));
            }
            return;
        }
        // The computer that left may have been the one in use: what stays decides whether the person seems away.
        ReentrantLock turn = presenceTurn(session.id);
        turn.lock();
        try {
            announceAway(session.id, false);
        } finally {
            turn.unlock();
        }
    }

    /* Every device of the person takes the profile as it is stored now, and the others learn of it the way it should seem
       to them. Read with the person's turn held, so two devices changing at once end in the same order everywhere. */
    static void publishProfile(String person) {
        ReentrantLock turn = presenceTurn(person);
        turn.lock();
        try {
            changeLook(Saveable.findById(Profile.class, person));
        } finally {
            turn.unlock();
        }
    }

    // Hiding looks like leaving, and showing up again like arriving.
    private static void changeLook(Profile profile) {
        List<Session> own = sessionsOf(profile.getId());
        if (own.isEmpty()) {
            return;
        }
        Session.Look before = own.getLast().look;
        Session.Look after = ProfileService.look(profile);
        own.forEach(session -> session.look = after);
        toPerson(profile.getId(), profileUpdate(ProfileService.view(profile, true)), null);
        Session latest = latest(profile.getId());
        if (latest == null) {
            return;
        }
        if (after.hidden()) {
            if (!before.hidden()) {
                everyoneBut(profile.getId(), offline(profile.getId()));
            }
            return;
        }
        if (before.hidden()) {
            broadcastPresence(latest);
        } else if (!before.equals(after)) {
            announceChange(latest);
        }
        String update = profileUpdate(ProfileService.view(profile, false));
        forEachSession(session -> {
            if (session.modern() && !session.id.equals(profile.getId())) {
                session.send(update);
            }
        });
    }

    private static String profileUpdate(JsonObject view) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "profile.update");
        event.add("profile", view);
        return event.toString();
    }

    /* A person joined or left a space: whoever is in it sees their presence again, and they see everyone's, since the
       spaces two people share are part of what each knows about the other. */
    static void reintroduce(String person, Collection<String> others) {
        List<String> rest = others.stream().filter(other -> !other.equals(person)).toList();
        showTo(person, rest);
        rest.forEach(other -> showTo(other, List.of(person)));
    }

    /* Whoever just entered a group was told of its people when they shared none of it with them: everyone with one of the
       new groups is shown to that connection again. Nobody else is sent, and the other connections already know. */
    private static void showGroupMates(Session viewer, Set<String> gained) {
        for (String person : PEOPLE.keySet()) {
            Session known = latest(person);
            if (!person.equals(viewer.id) && known != null && !Collections.disjoint(known.groups, gained)) {
                whilePresent(person, shown -> viewer.send(peerFrame("peer", shown, viewer)));
            }
        }
    }

    private static void showTo(String subject, List<String> viewers) {
        whilePresent(subject,
                shown -> viewers.forEach(person -> sessionsOf(person).forEach(viewer -> viewer.send(peerFrame("peer", shown, viewer)))));
    }

    // With the subject's turn held, so nobody is shown as present after they were announced gone.
    private static void whilePresent(String subject, Consumer<Session> show) {
        ReentrantLock turn = presenceTurn(subject);
        turn.lock();
        try {
            Session shown = latest(subject);
            if (shown != null && !shown.invisible()) {
                show.accept(shown);
            }
        } finally {
            turn.unlock();
        }
    }

    private static String offline(String person) {
        JsonObject offline = new JsonObject();
        offline.addProperty("t", "offline");
        offline.addProperty("id", person);
        return offline.toString();
    }

    private static void everyoneBut(String person, String json) {
        forEachSession(other -> {
            if (!other.id.equals(person)) {
                other.send(json);
            }
        });
    }

    private static void broadcastPresence(Session session) {
        announce("online", session);
    }

    private static void announceChange(Session session) {
        announce("peer", session);
    }

    private static void announce(String type, Session session) {
        if (session.invisible()) {
            return;
        }
        forEachSession(other -> {
            if (!other.id.equals(session.id) && other.open()) {
                other.send(peerFrame(type, session, other));
            }
        });
    }

    private static String peerFrame(String type, Session person, Session viewer) {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", type);
        frame.add("peer", presence(person, viewer));
        return frame.toString();
    }

    /* Only the groups and spaces the two have in common: being in a private one is nobody else's business. */
    private static JsonObject presence(Session person, Session viewer) {
        JsonObject peer = new JsonObject();
        peer.addProperty("id", person.id);
        peer.addProperty("pub", person.pub);
        peer.addProperty("name", person.name);
        JsonArray shared = new JsonArray();
        person.groups.stream().filter(viewer.groups::contains).forEach(shared::add);
        peer.add("groups", shared);
        if (viewer.modern()) {
            // Apart from the groups: apps up to 2.4.0 drop a group list that grows past 128 entries.
            JsonArray spaces = new JsonArray();
            person.spaces.stream().filter(viewer.spaces::contains).forEach(spaces::add);
            peer.add("spaces", spaces);
            Session.Look look = person.look;
            peer.addProperty("status", shownStatus(person.id, look.status()));
            peer.addProperty("statusText", look.statusText());
            peer.addProperty("accent", look.accent());
            peer.addProperty("avatar", look.avatar());
            peer.addProperty("banner", look.banner());
            peer.addProperty("profileAt", look.updatedAt());
        }
        return peer;
    }

    private static boolean verify(byte[] pub, byte[] data, byte[] signature) {
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(pub)));
            verifier.update(data);
            return verifier.verify(signature);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    static String fingerprint(byte[] pub) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pub), 0, 10);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Pending(String challenge) {
    }

    /* A routed frame as each receiver sees it, written once for all who see the same. Only the list of calls someone is in
       differs: it names the channels both sides take part in. */
    private record Outgoing(String from, JsonObject payload, String[] channels, String whole, Map<BitSet, String> narrowed) {

        static Outgoing of(Session from, JsonObject payload) {
            String[] channels = new String[0];
            if (payload.has("rooms") && payload.get("rooms").isJsonArray()) {
                // No app lists more calls than this, and every receiver is checked against each one.
                JsonArray listed = new JsonArray();
                List<String> named = new ArrayList<>();
                for (JsonElement el : payload.getAsJsonArray("rooms")) {
                    String room = el.isJsonObject() ? Fields.text(el.getAsJsonObject(), "room") : "";
                    boolean channel = Ids.matches(Ids.CHANNEL, room);
                    if (listed.size() < MAX_LISTED_ROOMS && (!channel || from.mayTalk(room))) {
                        listed.add(el);
                        named.add(channel ? room : null);
                    }
                }
                payload.add("rooms", listed);
                channels = named.toArray(String[]::new);
            }
            return new Outgoing(from.id, payload, channels, envelope(from.id, payload, 0).toString(), new HashMap<>());
        }

        String seenBy(Session target) {
            BitSet hidden = new BitSet();
            for (int i = 0; i < channels.length; i++) {
                if (channels[i] != null && !target.canRead(channels[i])) {
                    hidden.set(i);
                }
            }
            return hidden.isEmpty() ? whole : narrowed.computeIfAbsent(hidden, this::without);
        }

        private String without(BitSet hidden) {
            JsonArray rooms = new JsonArray();
            JsonArray all = payload.getAsJsonArray("rooms");
            for (int i = 0; i < all.size(); i++) {
                if (!hidden.get(i)) {
                    rooms.add(all.get(i));
                }
            }
            JsonObject shown = new JsonObject();
            payload.entrySet().forEach(entry -> shown.add(entry.getKey(), entry.getValue()));
            shown.add("rooms", rooms);
            return envelope(from, shown, 0).toString();
        }
    }
}
