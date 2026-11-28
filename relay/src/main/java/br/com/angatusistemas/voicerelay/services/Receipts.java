package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.ReadState;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * How far each person has received and read each conversation, the ticks of the chat: one row per person and
 * conversation, moved only forward. Delivered moves when the server hands a message to one of the person's devices, or
 * when the person reconnects and learns what they missed; read moves when the person looks at the conversation. Every
 * change goes to the conversation's sessions, so the author sees one tick, two, then two blue ones; in a crowded
 * conversation the changes are gathered for a moment first, so they do not multiply by the size of the audience.
 *
 * @author Angatu Sistemas
 */
public final class Receipts {

    private static final String TABLE = Saveable.tableName(ReadState.class);
    private static final int MAX_ROWS = 500;
    private static final int CROWD = 32;
    private static final int BATCH = 100;
    private static final long GATHER_MS = 1_000;
    // Cursors waiting to be told, by conversation and then person; an entry lives for one gathering.
    private static final Map<String, Map<String, JsonObject>> GATHERING = new ConcurrentHashMap<>();

    private Receipts() {
    }

    public static void start() {
        Saveable.createIndex(ReadState.class, "chat");
    }

    static String id(String person, String chat) {
        return person + "|" + chat;
    }

    /* Several people at once, for one new message, in short transactions so other writes pass in between. In a crowd the
       event goes to the author alone: the ticks it moves are on the author's message, and sending every cursor to every
       member costs the square of the audience, in traffic and in memory. */
    static void delivered(String chat, long seq, Collection<String> persons, String author) {
        List<String> all = List.copyOf(persons);
        JsonArray views = new JsonArray();
        for (int from = 0; from < all.size(); from += BATCH) {
            List<String> batch = all.subList(from, Math.min(all.size(), from + BATCH));
            Saveable.computeInTransaction(() -> {
                Map<String, ReadState> current = find(batch.stream().map(person -> id(person, chat)).toList());
                List<ReadState> changed = new ArrayList<>(batch.size());
                for (String person : batch) {
                    ReadState state = advance(current.get(id(person, chat)), person, chat, seq, 0);
                    if (state != null) {
                        changed.add(state);
                    }
                }
                Saveable.saveAll(changed);
                return changed;
            }).forEach(state -> views.add(view(state)));
        }
        if (views.isEmpty()) {
            return;
        }
        if (all.size() <= CROWD) {
            NetHub.toChat(chat, event(chat, views), null);
        } else {
            NetHub.toPerson(author, event(chat, views), null);
        }
    }

    /* One person catching up on many conversations at once. */
    static void caughtUp(String person, Map<String, Long> lastSeqs) {
        if (lastSeqs.isEmpty()) {
            return;
        }
        List<ReadState> moved = Saveable.computeInTransaction(() -> {
            Map<String, ReadState> current = find(lastSeqs.keySet().stream().map(chat -> id(person, chat)).toList());
            List<ReadState> changed = new ArrayList<>();
            lastSeqs.forEach((chat, seq) -> {
                ReadState state = advance(current.get(id(person, chat)), person, chat, seq, 0);
                if (state != null) {
                    changed.add(state);
                }
            });
            Saveable.saveAll(changed);
            return changed;
        });
        // Private conversations first: their ticks are the ones someone is most likely watching.
        moved.stream().sorted(Comparator.comparing((ReadState state) -> !state.getChat().startsWith("dm:")))
                .forEach(state -> announce(state.getChat(), state));
    }

    /* Returns the read cursor after the call; reading also means having received. */
    static long read(String person, String chat, long seq) {
        ReadState[] moved = new ReadState[1];
        long cursor = Saveable.computeInTransaction(() -> {
            ReadState current = Saveable.findById(ReadState.class, id(person, chat));
            moved[0] = advance(current, person, chat, seq, seq);
            if (moved[0] == null) {
                return current == null ? 0 : current.getLastSeq();
            }
            moved[0].save();
            return moved[0].getLastSeq();
        });
        if (moved[0] != null) {
            announce(chat, moved[0]);
        }
        return cursor;
    }

    // How far the person read each of these conversations, in one query.
    static Map<String, Long> readCursors(String person, List<String> chats) {
        Map<String, Long> cursors = new HashMap<>();
        find(chats.stream().map(chat -> id(person, chat)).toList())
                .forEach((id, state) -> cursors.put(id.substring(person.length() + 1), state.getLastSeq()));
        return cursors;
    }

    static void forget(Collection<String> chats) {
        if (!chats.isEmpty()) {
            Saveable.query(ReadState.class, "DELETE FROM " + TABLE + " WHERE json_extract(data,'$.chat') IN ("
                    + MessageStore.placeholders(chats.size()) + ")", chats.toArray());
        }
    }

    static JsonArray of(String chat) {
        JsonArray all = new JsonArray();
        List<ReadState> rows = Saveable.query(ReadState.class, "SELECT data FROM " + TABLE + " WHERE json_extract(data,'$.chat')=? LIMIT ?",
                chat, MAX_ROWS);
        rows.forEach(row -> all.add(view(row)));
        return all;
    }

    private static Map<String, ReadState> find(List<String> ids) {
        Map<String, ReadState> found = new HashMap<>();
        if (!ids.isEmpty()) {
            Saveable.query(ReadState.class, "SELECT data FROM " + TABLE + " WHERE id IN (" + MessageStore.placeholders(ids.size()) + ")",
                    ids.toArray()).forEach(state -> found.put(state.getId(), state));
        }
        return found;
    }

    /* Called inside a transaction, so a read and a delivery arriving together never undo each other. The state to save, or
       null when nothing moved. */
    private static ReadState advance(ReadState current, String person, String chat, long delivered, long read) {
        ReadState state = current;
        if (state == null) {
            state = new ReadState();
            state.setId(id(person, chat));
        }
        long newRead = Math.max(state.getLastSeq(), read);
        long newDelivered = Math.max(Math.max(state.getDeliveredSeq(), delivered), newRead);
        boolean labelled = chat.equals(state.getChat()) && person.equals(state.getPerson());
        if (newRead == state.getLastSeq() && newDelivered == state.getDeliveredSeq() && labelled) {
            return null;
        }
        state.setChat(chat);
        state.setPerson(person);
        state.setLastSeq(newRead);
        state.setDeliveredSeq(newDelivered);
        return state;
    }

    private static JsonObject view(ReadState state) {
        JsonObject out = new JsonObject();
        out.addProperty("person", state.getPerson());
        out.addProperty("d", state.getDeliveredSeq());
        out.addProperty("r", state.getLastSeq());
        return out;
    }

    private static void announce(String chat, ReadState moved) {
        AtomicInteger audience = new AtomicInteger();
        NetHub.forEachMember(chat, session -> audience.incrementAndGet());
        if (audience.get() <= CROWD) {
            JsonArray one = new JsonArray();
            one.add(view(moved));
            NetHub.toChat(chat, event(chat, one), null);
            return;
        }
        boolean[] first = new boolean[1];
        GATHERING.compute(chat, (key, waiting) -> {
            first[0] = waiting == null;
            Map<String, JsonObject> gathered = waiting == null ? new HashMap<>() : waiting;
            gathered.put(moved.getPerson(), view(moved));
            return gathered;
        });
        if (first[0]) {
            Thread.startVirtualThread(() -> tellLater(chat));
        }
    }

    private static void tellLater(String chat) {
        try {
            Thread.sleep(GATHER_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        Map<String, JsonObject> gathered = GATHERING.remove(chat);
        if (gathered != null) {
            JsonArray all = new JsonArray();
            gathered.values().forEach(all::add);
            NetHub.toChat(chat, event(chat, all), null);
        }
    }

    private static String event(String chat, JsonArray changed) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.receipts");
        event.addProperty("chat", chat);
        event.add("receipts", changed);
        return event.toString();
    }
}
