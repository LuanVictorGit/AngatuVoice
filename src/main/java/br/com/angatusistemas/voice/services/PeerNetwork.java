package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.lib.task.Task;
import br.com.angatusistemas.voice.entities.Group;
import br.com.angatusistemas.voice.entities.Peer;
import br.com.angatusistemas.voice.entities.Setting;
import br.com.angatusistemas.voice.utils.Crypto;
import br.com.angatusistemas.voice.utils.Ids;
import br.com.angatusistemas.voice.utils.Json;
import br.com.angatusistemas.voice.utils.Version;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.javalin.http.BadRequestResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Everything between this person and the others, all of it through the Angatu Voice server: who is online, chat, call
 * state and signalling. The server routes; every message is still signed here and verified by whoever receives it.
 *
 * @author Angatu Sistemas
 */
public final class PeerNetwork {

    private static final String SERVER = System.getProperty("angatu.server", "wss://voice.angatusistemas.com.br");
    private static final String DEVICE_KEY = "_net.device";
    private static final int PROTOCOL = 2;
    private static final long REQUEST_TIMEOUT_MS = 15_000;
    private static final long KICK_WAIT_MS = 60_000;
    private static final long BAN_WAIT_MS = 600_000;
    private static final int MAX_SIGNAL_BYTES = 64 * 1024;
    private static final int MAX_ROOMS = 128;
    private static final long TICK_MS = 1_000;
    private static final long PING_EVERY_MS = 3_000;
    private static final int MAX_SPACES = 128;
    private static final int MAX_STATUS_TEXT = 128;
    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Set<String> STATUSES = Set.of("online", "idle", "dnd");
    private static final Set<String> SIGNAL_KINDS = Set.of("offer", "answer", "candidate", "bye", "state");

    private static final Map<String, Person> ONLINE = new ConcurrentHashMap<>();
    private static final Set<String> AVATAR_ASKED = ConcurrentHashMap.newKeySet();
    // Who came or went on this connection before its welcome arrived, so the welcome's list does not undo it.
    private static final Set<String> EARLY_ARRIVED = ConcurrentHashMap.newKeySet();
    private static final Set<String> EARLY_GONE = ConcurrentHashMap.newKeySet();
    // Joining a call and being taken out of one are decided one at a time.
    private static final Object CALLS = new Object();
    private static final Map<String, CompletableFuture<JsonObject>> WAITING = new ConcurrentHashMap<>();
    private static final AtomicLong REQUESTS = new AtomicLong();

    private static volatile IdentityService.Self self;
    private static volatile ServerLink link;
    private static volatile JsonObject turn;
    private static volatile boolean welcomed;
    private static volatile long lastPing;
    private static volatile long lastRttReport;
    private static volatile int lastReportedRtt = -1000;
    private static final long RTT_REPORT_EVERY_MS = 15_000;
    private static final int RTT_REPORT_CHANGE_MS = 15;
    private static final int MAX_REPORTED_RTT_MS = 10_000;
    private static final Map<String, Integer> PEER_RTT = new ConcurrentHashMap<>();

    private PeerNetwork() {
    }

    public static void start() {
        self = IdentityService.load();
        link = new ServerLink(SERVER + "/ws/net", self, PeerNetwork::helloFrame, PeerNetwork::dispatchSafely, PeerNetwork::onServerLost);
        link.start();
        Task.runTimerWithFixedDelay(PeerNetwork::tick, TICK_MS, TICK_MS);
    }

    public static void stop() {
        ServerLink current = link;
        if (current != null) {
            current.stop();
        }
    }

    public static IdentityService.Self me() {
        return self;
    }

    public static boolean connected() {
        ServerLink current = link;
        return current != null && current.isReady();
    }

    public static String httpBase() {
        return SERVER.replaceFirst("^ws", "http");
    }

    public static String streamUrl() {
        return SERVER + "/ws/stream";
    }

    public static JsonObject turn() {
        return turn;
    }

    /* One question to the server and its answer. The server is the authority, so a refusal comes back as its own words. */
    public static JsonObject request(JsonObject frame) {
        ServerLink current = link;
        if (current == null || !current.isReady()) {
            throw new Offline();
        }
        String r = Long.toString(REQUESTS.incrementAndGet(), 36);
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        WAITING.put(r, answer);
        frame.addProperty("r", r);
        current.send(frame);
        try {
            JsonObject res = answer.get(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (!accepted(res)) {
                throw new Refused(res.has("error") ? text(res, "error", 300) : "O servidor recusou o pedido.");
            }
            return res;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Offline();
        } catch (ExecutionException | TimeoutException e) {
            throw new Offline();
        } finally {
            WAITING.remove(r);
        }
    }

    /* A question nobody waits for. An accepted answer is handled on the network thread, in order with everything else the
       server sends; the last argument runs whatever happens. */
    static void ask(JsonObject frame, Consumer<JsonObject> onAnswer, Runnable onSettled) {
        ServerLink current = link;
        if (current == null || !current.isReady()) {
            onSettled.run();
            return;
        }
        String r = Long.toString(REQUESTS.incrementAndGet(), 36);
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        answer.orTimeout(REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS).whenComplete((res, failure) -> {
            WAITING.remove(r);
            try {
                if (res != null && accepted(res)) {
                    onAnswer.accept(res);
                }
            } catch (RuntimeException e) {
                Console.error("answer not handled", e);
            } finally {
                onSettled.run();
            }
        });
        WAITING.put(r, answer);
        frame.addProperty("r", r);
        current.send(frame);
    }

    private static boolean accepted(JsonObject res) {
        return res.has("ok") && res.get("ok").getAsBoolean();
    }

    /* Fire and forget: typing and read marks have no answer worth waiting for. */
    public static void tell(JsonObject frame) {
        sendToServer(frame);
    }

    private static void sendToServer(JsonObject frame) {
        ServerLink current = link;
        if (current != null) {
            current.send(frame);
        }
    }

    private static void route(String to, JsonObject payload) {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "route");
        frame.addProperty("to", to);
        frame.add("f", payload);
        sendToServer(frame);
    }

    private static String roomTarget(String room) {
        String me = self.id();
        if (room.startsWith("dm:")) {
            String[] pair = room.substring(3).split("\\+");
            return pair[0].equals(me) ? pair[1] : pair[0];
        }
        return room;
    }

    public static void setCall(String room, boolean joined) {
        String me = self.id();
        // A channel can always be left, even after access to it is gone.
        boolean channel = Ids.matches(Ids.CHANNEL, room);
        synchronized (CALLS) {
            if (joined) {
                requireJoinable(room, me);
            } else if (!channel && !validRoom(room, me)) {
                throw new IllegalArgumentException("invalid room");
            }
            boolean already = CallService.isIn(room, me);
            // A voice channel is somewhere to drop into: it never rings anyone.
            boolean started = joined && !channel && !already && CallService.members(room).isEmpty();
            CallService.set(room, me, joined);
            if (!joined) {
                CallService.exit(room);
            } else if (!already) {
                CallService.enter(room, started, System.currentTimeMillis());
            }
            route(roomTarget(room), callFrame(room, joined, started));
        }
        afterRoomChange(room);
    }

    private static void requireJoinable(String room, String me) {
        if (ServerInfo.invisible()) {
            throw new BadRequestResponse("Você está invisível. Mude seu status para entrar em chamadas.");
        }
        if (Ids.matches(Ids.CHANNEL, room)) {
            if (SpaceDirectory.voiceChannel(room).isEmpty()) {
                throw new BadRequestResponse("Canal de voz não encontrado.");
            }
            if (!SpaceDirectory.mayConnect(room)) {
                throw new BadRequestResponse("Você não tem permissão para entrar neste canal de voz.");
            }
        } else if (!validRoom(room, me)) {
            throw new IllegalArgumentException("invalid room");
        }
    }

    private static JsonObject callFrame(String room, boolean joined, boolean ring) {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "call");
        frame.addProperty("room", room);
        frame.addProperty("joined", joined);
        frame.addProperty("ring", ring);
        return frame;
    }

    /* Takes this person out of a call they may no longer be in; the page hears why and closes its connections. */
    private static void leaveCall(String room, String reason) {
        synchronized (CALLS) {
            CallService.set(room, self.id(), false);
            CallService.exit(room);
            route(roomTarget(room), callFrame(room, false, false));
        }
        afterRoomChange(room);
        LiveHub.emit("call.removed", Map.of("room", room, "reason", reason));
    }

    static void leaveAllCalls(String reason) {
        CallService.own().forEach(call -> leaveCall(call.room(), reason));
    }

    /* After any change to the spaces: whoever lost a voice channel leaves its call here, this person included. */
    static void reconcileChannelCalls() {
        for (CallService.OwnCall call : CallService.own()) {
            if (Ids.matches(Ids.CHANNEL, call.room()) && !SpaceDirectory.mayConnect(call.room())) {
                leaveCall(call.room(), "access");
            }
        }
        String me = self.id();
        CallService.snapshot().forEach((room, members) -> {
            if (Ids.matches(Ids.CHANNEL, room)) {
                for (String id : members) {
                    Person person = ONLINE.get(id);
                    if (!id.equals(me) && (person == null || !roomAllowed(person, room))) {
                        takeOut(room, id);
                    }
                }
            }
        });
    }

    // The voice channels of a space where someone other than this person is, with who they are.
    static Map<String, List<String>> othersInVoice(String space) {
        String me = self.id();
        Map<String, List<String>> found = new HashMap<>();
        CallService.snapshot().forEach((room, members) -> {
            if (SpaceDirectory.channel(room).filter(channel -> channel.space().id().equals(space)).isPresent()) {
                List<String> others = members.stream().filter(id -> !id.equals(me)).toList();
                if (!others.isEmpty()) {
                    found.put(room, others);
                }
            }
        });
        return found;
    }

    static void removeFromCalls(Map<String, List<String>> present, Set<String> allowed) {
        present.forEach((room, members) -> members.stream().filter(id -> !allowed.contains(id)).forEach(id -> takeOut(room, id)));
    }

    static void spaceGone(String space) {
        ONLINE.replaceAll((id, person) -> person.without(space));
        reconcileChannelCalls();
    }

    private static void takeOut(String room, String person) {
        if (CallService.set(room, person, false)) {
            afterRoomChange(room);
        }
    }

    public static void declineCall(String room) {
        if (!validRoom(room, self.id())) {
            throw new IllegalArgumentException("invalid room");
        }
        if (!CallService.decline(room)) {
            return;
        }
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "decline");
        frame.addProperty("room", room);
        for (String member : CallService.members(room)) {
            route(member, frame);
        }
        emitIncoming();
    }

    public static void signal(String room, String to, String kind, JsonElement data) {
        Person person = ONLINE.get(to);
        if (person == null || !roomAllowed(person, room) || !SIGNAL_KINDS.contains(kind) || data == null
                || data.toString().length() > MAX_SIGNAL_BYTES) {
            throw new IllegalArgumentException("signal refused");
        }
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "sig");
        frame.addProperty("room", room);
        frame.addProperty("kind", kind);
        frame.add("data", data);
        route(to, frame);
    }

    public static void forget(String id) {
        dropFromRooms(id);
        Peer peer = Saveable.findById(Peer.class, id);
        if (peer != null) {
            peer.delete();
        }
    }

    public static List<PeerView> peers() {
        List<Peer> known = new ArrayList<>(Saveable.query(Peer.class, "SELECT data FROM " + Saveable.tableName(Peer.class)
                + " ORDER BY json_extract(data,'$.lastSeen') DESC LIMIT 200"));
        // Everyone online is listed, however many others were seen more recently.
        Set<String> missing = new HashSet<>(ONLINE.keySet());
        known.forEach(peer -> missing.remove(peer.getId()));
        known.addAll(stored(missing).values());
        Map<String, Integer> names = HashMap.newHashMap(known.size());
        known.forEach(p -> names.merge(p.getName().toLowerCase(), 1, Integer::sum));
        int rtt = link == null ? ServerLink.NO_RTT : link.rtt();
        boolean modern = ServerInfo.modern();
        List<PeerView> views = new ArrayList<>(known.size());
        for (Peer p : known) {
            Person person = ONLINE.get(p.getId());
            // Offline, only the pictures and the colour last seen are shown: a status or spaces would be guesses.
            Look look = person != null ? person.look : modern ? Look.of(p) : Look.NONE;
            views.add(new PeerView(p.getId(), p.getName(), person != null, person == null ? List.of() : List.copyOf(person.groups),
                    names.get(p.getName().toLowerCase()) > 1, p.getLastSeen(), AvatarService.version(p.getAvatar()),
                    person == null ? ServerLink.NO_RTT : pathTo(p.getId(), rtt), look.status(), look.statusText(), look.accent(),
                    look.avatar(), look.banner(), person == null ? List.of() : List.copyOf(person.spaces)));
        }
        return views;
    }

    /* Everything between two people goes through the server, so the time to someone is this app's round trip to the
       server plus theirs, which each app reports. Before a person has reported theirs, there is no number to show. */
    public static Map<String, Integer> latency() {
        int rtt = link == null ? ServerLink.NO_RTT : link.rtt();
        Map<String, Integer> all = HashMap.newHashMap(ONLINE.size());
        ONLINE.keySet().forEach(id -> all.put(id, pathTo(id, rtt)));
        return all;
    }

    private static int pathTo(String id, int mine) {
        Integer theirs = PEER_RTT.get(id);
        return mine < 0 || theirs == null ? ServerLink.NO_RTT : mine + theirs;
    }

    /* Told to everyone now and then, and sooner when it changed noticeably. */
    private static void reportRtt(long now) {
        ServerLink current = link;
        int rtt = current == null ? ServerLink.NO_RTT : current.rtt();
        if (rtt < 0 || !current.isReady()) {
            return;
        }
        if (Math.abs(rtt - lastReportedRtt) < RTT_REPORT_CHANGE_MS && now - lastRttReport < RTT_REPORT_EVERY_MS) {
            return;
        }
        lastReportedRtt = rtt;
        lastRttReport = now;
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "rtt");
        frame.addProperty("ms", rtt);
        route("*", frame);
    }

    /* Groups are proved with a hash of their secret: the server can tell members apart without ever being able to invite anyone. */
    private static JsonObject helloFrame() {
        welcomed = false;
        EARLY_ARRIVED.clear();
        EARLY_GONE.clear();
        IdentityService.Self me = self;
        JsonObject hello = new JsonObject();
        hello.addProperty("pub", Crypto.b64(me.publicKey()));
        hello.addProperty("name", me.name());
        hello.addProperty("version", Version.current().toString());
        hello.addProperty("proto", PROTOCOL);
        hello.addProperty("device", deviceId());
        hello.add("groups", groupProofs());
        return hello;
    }

    /* Fixed per installation: the same person on two computers keeps both connected, while a reconnection replaces itself. */
    private static String deviceId() {
        Setting stored = Saveable.findById(Setting.class, DEVICE_KEY);
        if (stored != null && stored.getValue() != null && stored.getValue().matches("[0-9a-f]{16}")) {
            return stored.getValue();
        }
        byte[] random = new byte[8];
        new java.security.SecureRandom().nextBytes(random);
        Setting device = new Setting();
        device.setId(DEVICE_KEY);
        device.setValue(HexFormat.of().formatHex(random));
        device.save();
        return device.getValue();
    }

    private static JsonArray groupProofs() {
        JsonArray groups = new JsonArray();
        for (Group group : GroupService.list()) {
            if (group.getSecret() != null) {
                JsonObject proof = new JsonObject();
                proof.addProperty("id", group.getId());
                proof.addProperty("token", HexFormat.of().formatHex(Crypto.sha256(("AV3|group|" + group.getSecret()).getBytes(StandardCharsets.UTF_8))));
                groups.add(proof);
            }
        }
        return groups;
    }

    public static void groupsChanged() {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "groups");
        frame.add("groups", groupProofs());
        sendToServer(frame);
    }

    public static void renamed(String name) {
        self = IdentityService.load();
        ServerInfo.renamed(name);
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "name");
        frame.addProperty("name", name);
        sendToServer(frame);
    }

    static void away(boolean on) {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "away");
        frame.addProperty("on", on);
        sendToServer(frame);
    }

    private static void tick() {
        try {
            long now = System.currentTimeMillis();
            CallService.expire(now).forEach(PeerNetwork::announceMissed);
            IdleService.tick(now);
            if (now - lastPing >= PING_EVERY_MS) {
                lastPing = now;
                ServerLink current = link;
                if (current != null) {
                    current.keepAlive();
                }
                reportRtt(now);
                LiveHub.emit("net.latency", Map.of("peers", latency()));
            }
        } catch (RuntimeException e) {
            Console.error("network tick failed", e);
        }
    }

    private static void onServerLost() {
        WAITING.values().forEach(waiting -> waiting.completeExceptionally(new Offline()));
        WAITING.clear();
        LiveHub.emit("net", Map.of("connected", false));
    }

    private static void dispatchSafely(JsonObject frame) {
        try {
            dispatch(frame);
        } catch (RuntimeException e) {
            // The other apps may be newer than this one: a frame it cannot digest is not a reason to reconnect.
            Console.debug("frame ignored: " + e.getClass().getSimpleName());
        }
    }

    private static void dispatch(JsonObject frame) {
        String type = text(frame, "t", 32);
        switch (type) {
            case "welcome" -> onWelcome(frame);
            case "online" -> {
                Person person = person(frame.getAsJsonObject("peer"));
                noteEarly(person.id, true);
                boolean fresh = ONLINE.put(person.id, person) == null;
                greet(person, storePeers(List.of(person)).get(person.id), fresh);
            }
            case "peer" -> onPeerChanged(person(frame.getAsJsonObject("peer")));
            case "offline" -> {
                String id = text(frame, "id", 20);
                noteEarly(id, false);
                onPersonGone(id);
            }
            case "route" -> onRouted(frame);
            case "res" -> {
                CompletableFuture<JsonObject> waiting = WAITING.get(text(frame, "r", 16));
                if (waiting != null) {
                    waiting.complete(frame);
                }
            }
            case "kicked", "banned" -> {
                ServerLink current = link;
                if (current != null) {
                    current.holdOff("kicked".equals(type) ? KICK_WAIT_MS : BAN_WAIT_MS);
                }
                LiveHub.emit("net.refused", Map.of("reason", type));
            }
            default -> {
                if (!ServerEvents.handle(type, frame)) {
                    ChatService.onServerFrame(frame);
                }
            }
        }
    }

    private static void noteEarly(String id, boolean arrived) {
        if (!welcomed) {
            (arrived ? EARLY_ARRIVED : EARLY_GONE).add(id);
            (arrived ? EARLY_GONE : EARLY_ARRIVED).remove(id);
        }
    }

    private static Person person(JsonObject o) {
        Set<String> groups = new HashSet<>();
        array(o, "groups", 128).forEach(g -> groups.add(g.getAsString()));
        Set<String> spaces = new HashSet<>();
        array(o, "spaces", MAX_SPACES).forEach(element -> {
            if (Ids.matches(Ids.SPACE, element.getAsString())) {
                spaces.add(element.getAsString());
            }
        });
        String status = Json.text(o, "status");
        Look look = new Look(STATUSES.contains(status) ? status : "",
                IdentityService.clean(Json.text(o, "statusText"), MAX_STATUS_TEXT), matching(COLOR, Json.text(o, "accent")),
                matching(Ids.MEDIA, Json.text(o, "avatar")), matching(Ids.MEDIA, Json.text(o, "banner")));
        return new Person(text(o, "id", 20), IdentityService.clean(text(o, "name", 64)), text(o, "pub", 80), groups,
                Set.copyOf(spaces), look);
    }

    private static String matching(Pattern pattern, String value) {
        return pattern.matcher(value).matches() ? value : "";
    }

    /* Also runs after a reconnection: whoever came or went in the meantime is settled here, quietly, from the full list. */
    private static void onWelcome(JsonObject frame) {
        turn = frame.has("turn") ? frame.getAsJsonObject("turn") : null;
        // The spaces come first: who may be in which call is judged against them.
        ServerInfo.welcome(frame);
        ChatService.forget(SpaceDirectory.replace(array(frame, "spaces", MAX_SPACES)));
        Map<String, Person> present = new LinkedHashMap<>();
        for (String id : EARLY_ARRIVED) {
            Person person = ONLINE.get(id);
            if (person != null) {
                present.put(id, person);
            }
        }
        for (JsonElement el : array(frame, "peers", 1024)) {
            Person person = person(el.getAsJsonObject());
            if (!EARLY_GONE.contains(person.id)) {
                present.putIfAbsent(person.id, person);
            }
        }
        welcomed = true;
        EARLY_ARRIVED.clear();
        EARLY_GONE.clear();
        for (String id : List.copyOf(ONLINE.keySet())) {
            if (!present.containsKey(id)) {
                ONLINE.remove(id);
                dropFromRooms(id);
            }
        }
        Map<String, Peer> stored = storePeers(present.values());
        present.forEach((id, person) -> {
            boolean fresh = ONLINE.put(id, person) == null;
            greet(person, stored.get(id), false);
            if (!fresh) {
                LiveHub.emit("peer.relinked", Map.of("id", id));
            }
        });
        reconcileChannelCalls();
        // Permissions may have changed while this app was away, for people already in a call.
        SpaceDirectory.ids().forEach(VoiceAccess::verify);
        if (ServerInfo.invisible()) {
            leaveAllCalls("invisible");
        }
        ChatService.onWelcome(frame);
        // The server forgets with the connection: a computer still unused says so again.
        if (IdleService.away()) {
            away(true);
        }
        LiveHub.emit("net", Map.of("connected", true));
        Console.log("Conectado ao servidor, %d online", present.size());
    }

    private static void greet(Person person, Peer stored, boolean announce) {
        if (announce) {
            LiveHub.emit("peer.online", Map.of("id", person.id, "name", person.name));
        } else {
            LiveHub.emit("peer.changed", Map.of("id", person.id));
        }
        tellRooms(person);
        askForAvatar(person, stored);
    }

    private static void tellRooms(Person person) {
        JsonObject rooms = roomsFrame(person);
        if (rooms != null) {
            route(person.id, rooms);
        }
    }

    /* Presence is sent again for many small changes, so the database is only written when something it keeps differs. */
    private static void onPeerChanged(Person person) {
        noteEarly(person.id, true);
        Person before = ONLINE.put(person.id, person);
        if (before == null || !before.storedAs(person)) {
            storePeers(List.of(person));
        }
        LiveHub.emit("peer.changed", Map.of("id", person.id));
        // Sharing a new space or group opens its calls to the two: each tells the other the calls they are in.
        if (before != null && (!before.spaces.containsAll(person.spaces) || !before.groups.containsAll(person.groups))) {
            tellRooms(person);
        }
        for (String room : CallService.roomsOf(person.id)) {
            if (Ids.matches(Ids.CHANNEL, room) && !roomAllowed(person, room)) {
                takeOut(room, person.id);
            }
        }
    }

    private static void askForAvatar(Person person, Peer stored) {
        if ((stored == null || stored.getAvatar() == null) && AVATAR_ASKED.add(person.id)) {
            JsonObject ask = new JsonObject();
            ask.addProperty("t", "profile?");
            route(person.id, ask);
        }
    }

    /* Someone who wrote while this app was closed may never have been seen online: the chat needs them listed. */
    static void rememberSender(String id, String name) {
        if (id.equals(self.id()) || !Ids.matches(Ids.PERSON, id) || ONLINE.containsKey(id)) {
            return;
        }
        boolean added = Saveable.computeInTransaction(() -> {
            if (Saveable.exists(Peer.class, id)) {
                return false;
            }
            Peer peer = new Peer();
            peer.setId(id);
            peer.setName(IdentityService.clean(name));
            peer.setPublicKey("");
            peer.setFirstSeen(System.currentTimeMillis());
            peer.setLastSeen(peer.getFirstSeen());
            peer.save();
            return true;
        });
        if (added) {
            LiveHub.emit("peer.changed", Map.of("id", id));
        }
    }

    private static void onPersonGone(String id) {
        PEER_RTT.remove(id);
        Person gone = ONLINE.remove(id);
        if (gone != null) {
            LiveHub.emit("peer.offline", Map.of("id", id, "name", gone.name));
        }
        dropFromRooms(id);
    }

    private static void dropFromRooms(String id) {
        for (String room : CallService.dropPeer(id)) {
            afterRoomChange(room);
        }
    }

    // One read and one write however many people there are.
    private static Map<String, Peer> storePeers(Collection<Person> people) {
        boolean modern = ServerInfo.modern();
        return Saveable.computeInTransaction(() -> {
            Map<String, Peer> known = stored(people.stream().map(Person::id).toList());
            long now = System.currentTimeMillis();
            List<Peer> rows = new ArrayList<>(people.size());
            for (Person person : people) {
                Peer peer = known.get(person.id);
                if (peer == null) {
                    peer = new Peer();
                    peer.setId(person.id);
                    peer.setFirstSeen(now);
                    known.put(person.id, peer);
                }
                peer.setName(person.name);
                peer.setPublicKey(person.pub);
                peer.setLastSeen(now);
                peer.setGroups(List.copyOf(person.groups));
                if (modern) {
                    peer.setAccent(person.look.accent());
                    peer.setAvatarMedia(person.look.avatar());
                    peer.setBannerMedia(person.look.banner());
                }
                rows.add(peer);
            }
            Saveable.saveAll(rows);
            return known;
        });
    }

    static Map<String, Peer> stored(Collection<String> ids) {
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        String marks = String.join(",", Collections.nCopies(ids.size(), "?"));
        return Saveable.query(Peer.class, "SELECT data FROM " + Saveable.tableName(Peer.class) + " WHERE id IN (" + marks + ")",
                ids.toArray()).stream().collect(Collectors.toMap(Peer::getId, Function.identity()));
    }

    static Optional<String> onlineName(String id) {
        return Optional.ofNullable(ONLINE.get(id)).map(Person::name);
    }

    private static JsonObject roomsFrame(Person person) {
        long now = System.currentTimeMillis();
        JsonArray rooms = new JsonArray();
        for (CallService.OwnCall call : CallService.own()) {
            if (roomAllowed(person, call.room())) {
                JsonObject room = new JsonObject();
                room.addProperty("room", call.room());
                room.addProperty("ring", call.stillRinging(now));
                room.addProperty("age", now - call.since());
                rooms.add(room);
            }
        }
        if (rooms.isEmpty()) {
            return null;
        }
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "rooms");
        frame.add("rooms", rooms);
        return frame;
    }

    private static void onRouted(JsonObject envelope) {
        String from = text(envelope, "from", 20);
        JsonObject frame = envelope.getAsJsonObject("f");
        Person person = ONLINE.get(from);
        if (person == null) {
            return;
        }
        switch (text(frame, "t", 16)) {
            case "call" -> onCall(person, frame);
            case "rooms" -> onRooms(person, frame);
            case "decline" -> onDecline(person, frame);
            case "sig" -> onSignal(person, frame);
            case "profile" -> onProfile(person, frame);
            case "profile?" -> sendProfile(person.id);
            case "rtt" -> {
                if (frame.has("ms") && frame.get("ms").isJsonPrimitive()) {
                    int ms = frame.get("ms").getAsInt();
                    if (ms >= 0 && ms <= MAX_REPORTED_RTT_MS) {
                        PEER_RTT.put(person.id, ms);
                    }
                }
            }
            default -> { }
        }
    }

    private static void onCall(Person person, JsonObject f) {
        String room = text(f, "room", 80);
        if (!roomAllowed(person, room) || !f.has("joined")) {
            return;
        }
        boolean joined = f.get("joined").getAsBoolean();
        CallService.set(room, person.id, joined);
        afterRoomChange(room);
        if (joined && f.has("ring") && f.get("ring").getAsBoolean()) {
            ring(room, person, 0);
        }
    }

    // Unlike "call", this lists every room the person is in right now, so whatever they left while unreachable is cleared.
    private static void onRooms(Person person, JsonObject f) {
        Set<String> listed = new HashSet<>();
        for (JsonElement el : array(f, "rooms", MAX_ROOMS)) {
            JsonObject entry = el.getAsJsonObject();
            String room = text(entry, "room", 80);
            if (!roomAllowed(person, room)) {
                continue;
            }
            listed.add(room);
            if (CallService.set(room, person.id, true)) {
                afterRoomChange(room);
            }
            if (entry.has("ring") && entry.get("ring").getAsBoolean()) {
                ring(room, person, entry.has("age") ? entry.get("age").getAsLong() : 0);
            }
        }
        for (String room : CallService.roomsOf(person.id)) {
            if (!listed.contains(room)) {
                CallService.set(room, person.id, false);
                afterRoomChange(room);
            }
        }
    }

    private static void ring(String room, Person person, long ageMs) {
        if (Ids.matches(Ids.CHANNEL, room) || CallService.isIn(room, self.id()) || !CallService.isIn(room, person.id)) {
            return;
        }
        if (CallService.ring(room, person.id, person.name, ageMs, System.currentTimeMillis())) {
            emitIncoming();
        }
    }

    private static void onDecline(Person person, JsonObject f) {
        String room = text(f, "room", 80);
        if (!Ids.matches(Ids.CHANNEL, room) && roomAllowed(person, room) && CallService.isIn(room, self.id())) {
            LiveHub.emit("call.declined", Map.of("room", room, "id", person.id, "name", person.name));
        }
    }

    private static void onSignal(Person person, JsonObject f) {
        String room = text(f, "room", 80);
        String kind = text(f, "kind", 16);
        if (!roomAllowed(person, room) || !SIGNAL_KINDS.contains(kind) || !f.has("data")
                || f.get("data").toString().length() > MAX_SIGNAL_BYTES) {
            return;
        }
        LiveHub.emit("call.signal", Map.of("from", person.id, "room", room, "kind", kind, "data", f.get("data")));
    }

    public static void publishProfile() {
        route("*", profileFrame());
    }

    private static void sendProfile(String to) {
        if (AvatarService.own().isPresent()) {
            route(to, profileFrame());
        }
    }

    private static JsonObject profileFrame() {
        JsonObject frame = new JsonObject();
        frame.addProperty("t", "profile");
        frame.addProperty("avatar", AvatarService.own().orElse(""));
        return frame;
    }

    private static void onProfile(Person person, JsonObject f) {
        try {
            String avatar = text(f, "avatar", AvatarService.MAX_BYTES * 4 / 3 + 8);
            AvatarService.setPeer(person.id, avatar);
            LiveHub.emit("peer.profile", Map.of("id", person.id));
        } catch (IllegalArgumentException e) {
            Console.debug("profile refused: " + e.getMessage());
        }
    }

    private static boolean validRoom(String room, String me) {
        if (room.startsWith("dm:")) {
            return room.contains(me) && room.matches("dm:[0-9a-f]{20}\\+[0-9a-f]{20}");
        }
        if (Ids.matches(Ids.CHANNEL, room)) {
            return SpaceDirectory.voiceChannel(room).isPresent();
        }
        return Ids.matches(Ids.GROUP, room) ? GroupService.find(room) != null : room.equals(GroupService.PUBLIC);
    }

    /* Whether someone else takes part in a room: for a voice channel, someone whose spaces include the channel's. */
    private static boolean roomAllowed(Person person, String room) {
        String me = self.id();
        if (room.startsWith("dm:")) {
            return CallService.isDmRoom(room, me, person.id);
        }
        if (Ids.matches(Ids.CHANNEL, room)) {
            return SpaceDirectory.voiceChannel(room).filter(channel -> person.spaces.contains(channel.space().id())).isPresent();
        }
        return person.groups.contains(room) && validRoom(room, me);
    }

    private static void afterRoomChange(String room) {
        LiveHub.emit("call.state", Map.of("room", room, "members", CallService.members(room)));
        CallService.Settled settled = CallService.settle(room, self.id());
        if (settled.changed()) {
            emitIncoming();
        }
        if (settled.missed() != null) {
            announceMissed(settled.missed());
        }
    }

    static void refreshRinging() {
        emitIncoming();
    }

    private static void emitIncoming() {
        List<CallService.Incoming> ringing = CallService.ringing();
        LiveHub.emit("call.incoming", Map.of("calls", ringing));
        Notifications.ringing(ringing);
    }

    private static void announceMissed(CallService.Incoming call) {
        emitIncoming();
        LiveHub.emit("call.missed", Map.of("room", call.room(), "id", call.callerId(), "name", call.callerName()));
        Notifications.notify(call.callerName(), "Chamada perdida.");
    }

    private static String text(JsonObject o, String key, int max) {
        JsonElement el = o.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return "";
        }
        String value = el.getAsString();
        if (value.length() > max) {
            throw new IllegalArgumentException("field too long: " + key);
        }
        return value;
    }

    private static JsonArray array(JsonObject o, String key, int max) {
        JsonElement el = o.get(key);
        if (el == null || !el.isJsonArray() || el.getAsJsonArray().size() > max) {
            return new JsonArray();
        }
        return el.getAsJsonArray();
    }

    public record PeerView(String id, String name, boolean online, List<String> groups, boolean duplicateName, long lastSeen,
                           String avatar, int rtt, String status, String statusText, String accent, String avatarMedia,
                           String bannerMedia, List<String> spaces) {
    }

    private record Person(String id, String name, String pub, Set<String> groups, Set<String> spaces, Look look) {

        // Whether what the database keeps about the two is the same.
        boolean storedAs(Person other) {
            return name.equals(other.name) && pub.equals(other.pub) && groups.equals(other.groups)
                    && look.accent().equals(other.look.accent()) && look.avatar().equals(other.look.avatar())
                    && look.banner().equals(other.look.banner());
        }

        Person without(String space) {
            if (!spaces.contains(space)) {
                return this;
            }
            Set<String> left = new HashSet<>(spaces);
            left.remove(space);
            return new Person(id, name, pub, groups, Set.copyOf(left), look);
        }
    }

    // What a newer server says about how someone looks; all empty with an older one.
    private record Look(String status, String statusText, String accent, String avatar, String banner) {

        static final Look NONE = new Look("", "", "", "", "");

        static Look of(Peer stored) {
            return new Look("", "", Objects.requireNonNullElse(stored.getAccent(), ""),
                    Objects.requireNonNullElse(stored.getAvatarMedia(), ""), Objects.requireNonNullElse(stored.getBannerMedia(), ""));
        }
    }

    /** The server could not be asked: not connected, or no answer in time. */
    public static final class Offline extends RuntimeException {

        Offline() {
            super("server unreachable", null, false, false);
        }
    }

    /** The server answered no, with the words to show. */
    public static final class Refused extends RuntimeException {

        Refused(String message) {
            super(message, null, false, false);
        }
    }
}
