package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.console.Console;
import io.javalin.websocket.WsContext;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.jetty.websocket.api.Callback;

/**
 * One open connection of one person. A person may keep several at once, one per device; what they may read is decided
 * here, from the groups this connection proved, the space channels the person belongs to and the person's own id.
 *
 * @author Angatu Sistemas
 */
public final class Session {

    static final int FLOOD_FRAMES_PER_SECOND = 200;
    static final long SEND_WINDOW_MS = 10_000;

    /* What may wait to be written to sockets that stopped reading, in the bytes the server holds for it: for one
       connection, for all of them together before the ones behind are let go, and at most, on a heap of about 56 MB. */
    private static final long MAX_PENDING_BYTES = 4L * 1024 * 1024;
    private static final long MAX_TOTAL_PENDING_BYTES = 10L * 1024 * 1024;
    private static final long CEILING_PENDING_BYTES = 16L * 1024 * 1024;
    private static final long PENDING_ALLOWED_WHEN_FULL = 64 * 1024;
    private static final AtomicLong TOTAL_PENDING = new AtomicLong();

    final WsContext ctx;
    final String id;
    final String pub;
    final String device;
    final int proto;
    final String address;
    final String http;
    final Set<String> groups = ConcurrentHashMap.newKeySet();
    // Space channels and spaces of the person, kept in step with the database by SpaceSync, inside its transactions.
    final Map<String, Seat> channels = new ConcurrentHashMap<>();
    final Set<String> spaces = ConcurrentHashMap.newKeySet();
    final Map<String, Long> typing = new ConcurrentHashMap<>();
    private final AtomicLong pending = new AtomicLong();
    private final AtomicBoolean cut = new AtomicBoolean();
    volatile String name;
    volatile Look look = Look.PLAIN;
    volatile boolean saidBye;
    // Whether this computer has gone unused for a while, as its app reports it.
    volatile boolean away;
    private long windowStart;
    private int windowFrames;
    private long sendWindowStart;
    private int sendWindowCount;

    Session(WsContext ctx, String id, String pub, String device, int proto, String address, String http, String name) {
        this.ctx = ctx;
        this.id = id;
        this.pub = pub;
        this.device = device;
        this.proto = proto;
        this.address = address;
        this.http = http;
        this.name = name;
    }

    public String id() {
        return id;
    }

    public String address() {
        return address;
    }

    public boolean canRead(String chat) {
        if (NetHub.PUBLIC_GROUP.equals(chat)) {
            return true;
        }
        if (chat.startsWith("dm:")) {
            int plus = chat.indexOf('+');
            return plus > 0 && (id.equals(chat.substring(3, plus)) || id.equals(chat.substring(plus + 1)));
        }
        return groups.contains(chat) || channels.containsKey(chat);
    }

    // Whether the person may take part in the call of a space channel: a voice channel, with the permission to connect.
    boolean mayTalk(String channel) {
        Seat seat = channels.get(channel);
        return seat != null && seat.voice();
    }

    boolean invisible() {
        return look.hidden();
    }

    boolean open() {
        return ctx.session.isOpen();
    }

    boolean modern() {
        return proto >= 2;
    }

    /* Sending never blocks, so an app that stops reading would pile frames up in memory: past the bounds it is cut off.
       A closing frame would only queue behind what it is not reading, and the memory would stay held until it timed out. */
    void send(String text) {
        if (!open()) {
            return;
        }
        long size = utf8Length(text);
        long waiting = pending.get();
        long total = TOTAL_PENDING.get() + size;
        boolean behind = waiting > 0 && (waiting + size > MAX_PENDING_BYTES
                || total > MAX_TOTAL_PENDING_BYTES && waiting + size > PENDING_ALLOWED_WHEN_FULL);
        if (behind || total > CEILING_PENDING_BYTES && size > PENDING_ALLOWED_WHEN_FULL) {
            if (cut.compareAndSet(false, true)) {
                Console.log("%s cut off for not reading: %d bytes waiting, %d on the whole server", id.substring(0, 8), waiting, total);
                ctx.session.disconnect();
            }
            return;
        }
        pending.addAndGet(size);
        TOTAL_PENDING.addAndGet(size);
        Runnable written = () -> {
            pending.addAndGet(-size);
            TOTAL_PENDING.addAndGet(-size);
        };
        ctx.session.sendText(text, Callback.from(written, failure -> written.run()));
    }

    // The size of a frame as it is held to be written: most letters of a chat take one byte, others up to three.
    private static long utf8Length(String text) {
        long bytes = text.length();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x80) {
                // Each half of a surrogate pair counts two of the four bytes of the pair.
                bytes += c < 0x800 || Character.isSurrogate(c) ? 1 : 2;
            }
        }
        return bytes;
    }

    /* One socket delivers its frames one at a time, so these counters need no lock. */
    boolean allow() {
        long now = System.currentTimeMillis();
        if (now - windowStart >= 1_000) {
            windowStart = now;
            windowFrames = 0;
        }
        return ++windowFrames <= FLOOD_FRAMES_PER_SECOND;
    }

    boolean allowSend(int messages) {
        long now = System.currentTimeMillis();
        if (now - sendWindowStart >= SEND_WINDOW_MS) {
            sendWindowStart = now;
            sendWindowCount = 0;
        }
        if (sendWindowCount + messages > Settings.sendsPerTenSeconds()) {
            return false;
        }
        sendWindowCount += messages;
        return true;
    }

    record Seat(String space, boolean voice) {
    }

    // What others see of the person beside their name, the same on every device of theirs.
    record Look(String status, String statusText, String accent, String avatar, String banner, long updatedAt) {

        static final Look PLAIN = new Look("online", "", "", "", "", 0);

        boolean hidden() {
            return "invisible".equals(status);
        }
    }
}
