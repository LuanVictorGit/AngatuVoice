package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.AuditEntry;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The record of moderation, by the server's administrators and inside spaces. It keeps the newest 5,000 entries: no
 * space may hold more than 500 of them, and the server's own entries are the last to be dropped.
 *
 * @author Angatu Sistemas
 */
public final class AuditLog {

    private static final int KEPT = 5000;
    private static final int KEPT_PER_SPACE = 500;
    private static final int PAGE = 100;
    private static final int MAX_DETAIL = 200;
    private static final String TABLE = Saveable.tableName(AuditEntry.class);
    private static final String AT = "json_extract(data,'$.at')";
    private static final String SPACE = "json_extract(data,'$.space')";
    // Strictly rising, so the time of the last entry received is a safe cursor for the next page.
    private static final AtomicLong LAST = new AtomicLong();

    private AuditLog() {
    }

    public static void start() {
        Saveable.createIndex(AuditEntry.class, "at");
        Saveable.query(AuditEntry.class, "CREATE INDEX IF NOT EXISTS " + TABLE + "_space_at ON " + TABLE + "(" + SPACE + "," + AT + ")");
    }

    static void record(String by, String action, String target, String detail, String space) {
        AuditEntry entry = new AuditEntry();
        entry.setAt(LAST.updateAndGet(previous -> Math.max(previous + 1, System.currentTimeMillis())));
        entry.setBy(by);
        entry.setByName(ProfileService.nameOf(by));
        entry.setAction(action);
        entry.setTarget(target);
        entry.setDetail(TextRules.truncate(detail, MAX_DETAIL));
        entry.setSpace(space);
        Saveable.transaction(() -> {
            entry.save();
            if (!space.isEmpty()) {
                Saveable.query(AuditEntry.class, "DELETE FROM " + TABLE + " WHERE id IN (SELECT id FROM " + TABLE + " WHERE " + SPACE
                        + "=? ORDER BY " + AT + " DESC LIMIT -1 OFFSET ?)", space, KEPT_PER_SPACE);
            }
            long excess = Saveable.count(AuditEntry.class) - KEPT;
            if (excess > 0) {
                Saveable.query(AuditEntry.class, "DELETE FROM " + TABLE + " WHERE id IN (SELECT id FROM " + TABLE + " ORDER BY (" + SPACE
                        + "=''), " + AT + " LIMIT ?)", excess);
            }
        });
    }

    // Every entry, newest first, from before the given time.
    static JsonArray all(long before) {
        return views(Saveable.query(AuditEntry.class,
                "SELECT data FROM " + TABLE + " WHERE " + AT + "<? ORDER BY " + AT + " DESC LIMIT ?", before, PAGE));
    }

    static JsonArray ofSpace(String space, long before) {
        return views(Saveable.query(AuditEntry.class, "SELECT data FROM " + TABLE + " WHERE " + SPACE + "=? AND " + AT + "<? ORDER BY "
                + AT + " DESC LIMIT ?", space, before, PAGE));
    }

    private static JsonArray views(List<AuditEntry> entries) {
        List<String> targets = new ArrayList<>(entries.size());
        entries.stream().map(AuditEntry::getTarget).filter(t -> Ids.matches(Ids.PERSON, t)).forEach(targets::add);
        Map<String, Profile> people = ProfileService.many(targets);
        JsonArray list = new JsonArray();
        for (AuditEntry entry : entries) {
            JsonObject view = new JsonObject();
            view.addProperty("at", entry.getAt());
            view.addProperty("by", entry.getBy());
            view.addProperty("byName", entry.getByName());
            view.addProperty("action", entry.getAction());
            view.addProperty("target", entry.getTarget());
            Profile target = people.get(entry.getTarget());
            view.addProperty("targetName", target == null ? "" : target.getName());
            view.addProperty("detail", entry.getDetail());
            view.addProperty("space", entry.getSpace());
            list.add(view);
        }
        return list;
    }
}
