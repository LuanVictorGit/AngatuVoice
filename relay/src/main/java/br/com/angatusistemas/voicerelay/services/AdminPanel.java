package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Admin;
import br.com.angatusistemas.voicerelay.entities.Ban;
import br.com.angatusistemas.voicerelay.entities.Mute;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What the administrator's panel reads and changes: the server's figures, people, spaces, reports, the audit log and the
 * settings. Every call arrives already checked for an active administrator.
 *
 * @author Angatu Sistemas
 */
public final class AdminPanel {

    private static final int PEOPLE_PAGE = 50;
    private static final int SPACES_PAGE = 100;
    private static final int MAX_QUERY = 64;
    private static final String PROFILES = Saveable.tableName(Profile.class);
    private static final String SPACES = Saveable.tableName(Space.class);
    private static volatile long startedAt;

    private AdminPanel() {
    }

    // Called as the server starts: the time up counts from there, not from the first look at the panel.
    public static void start() {
        startedAt = System.currentTimeMillis();
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "admin.overview" -> overview();
            case "admin.people" -> people(frame);
            case "admin.spaces" -> spaces(frame);
            case "admin.space.delete" -> deleteSpace(session, frame);
            case "admin.audit" -> audit(frame);
            case "admin.settings.get" -> settings();
            case "admin.settings.set" -> changeSettings(session, frame);
            case "admin.reports" -> ReportService.list(frame);
            case "admin.report.resolve" -> ReportService.resolve(session, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    private static JsonObject overview() {
        Runtime runtime = Runtime.getRuntime();
        JsonObject answer = new JsonObject();
        answer.addProperty("online", NetHub.onlineCount());
        answer.addProperty("sessions", NetHub.sessionCount());
        answer.addProperty("people", Saveable.count(Profile.class));
        answer.addProperty("spaces", Saveable.count(Space.class));
        answer.addProperty("messageCount", MessageStore.count());
        // The running total: summing every row for each look at the panel would read the whole history.
        answer.addProperty("messageBytes", MessageStore.bytes());
        answer.addProperty("attachmentBytes", AttachmentStore.bytes());
        answer.addProperty("attachmentLimit", Settings.attachmentLimit());
        answer.addProperty("mediaBytes", MediaStore.bytes());
        answer.addProperty("mediaLimit", Settings.mediaLimit());
        answer.addProperty("openReports", ReportService.openCount());
        answer.addProperty("uptimeMs", System.currentTimeMillis() - startedAt);
        answer.addProperty("memoryUsed", runtime.totalMemory() - runtime.freeMemory());
        answer.addProperty("memoryMax", runtime.maxMemory());
        return answer;
    }

    private static JsonObject people(JsonObject frame) {
        String query = TextRules.fold(TextRules.truncate(Fields.text(frame, "q").strip(), MAX_QUERY));
        long offset = Math.max(0, Fields.number(frame, "offset", 0));
        List<Object> args = new ArrayList<>(4);
        if (!query.isEmpty()) {
            args.add(query);
            args.add(query);
        }
        args.add(PEOPLE_PAGE + 1);
        args.add(offset);
        // Matched inside the database, walking the "last seen" index, so only the page asked for is ever loaded.
        List<Profile> rows = Saveable.query(Profile.class, "SELECT data FROM " + PROFILES + (query.isEmpty() ? ""
                : " WHERE instr(json_extract(data,'$.searchName'),?)>0 OR instr(id,?)=1")
                + " ORDER BY json_extract(data,'$.lastSeen') DESC LIMIT ? OFFSET ?", args.toArray());
        List<Profile> page = rows.subList(0, Math.min(rows.size(), PEOPLE_PAGE));
        List<String> ids = page.stream().map(Profile::getId).toList();
        Map<String, Ban> bans = byId(Ban.class, ids, Ban::getId);
        Map<String, Mute> mutes = byId(Mute.class, ids, Mute::getId);
        Map<String, Admin> admins = byId(Admin.class, ids, Admin::getId);
        long now = System.currentTimeMillis();
        JsonArray people = new JsonArray();
        for (Profile profile : page) {
            String id = profile.getId();
            Mute mute = mutes.get(id);
            JsonObject person = new JsonObject();
            person.addProperty("id", id);
            person.addProperty("name", profile.getName());
            person.addProperty("online", NetHub.visible(id));
            person.addProperty("banned", bans.containsKey(id));
            person.addProperty("mutedUntil", mute == null || mute.getUntil() <= now ? 0 : mute.getUntil());
            person.addProperty("admin", admins.containsKey(id));
            person.addProperty("firstSeen", profile.getFirstSeen());
            person.addProperty("lastSeen", profile.getLastSeen());
            people.add(person);
        }
        JsonObject answer = new JsonObject();
        answer.add("people", people);
        answer.addProperty("next", rows.size() > PEOPLE_PAGE ? offset + PEOPLE_PAGE : 0);
        return answer;
    }

    private static <T> Map<String, T> byId(Class<T> type, List<String> ids, Function<T, String> id) {
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        return Saveable.query(type, "SELECT data FROM " + Saveable.tableName(type) + " WHERE id IN ("
                + MessageStore.placeholders(ids.size()) + ")", ids.toArray()).stream().collect(Collectors.toMap(id, Function.identity()));
    }

    private static JsonObject spaces(JsonObject frame) {
        long offset = Math.max(0, Fields.number(frame, "offset", 0));
        List<Space> rows = Saveable.query(Space.class, "SELECT data FROM " + SPACES
                + " ORDER BY json_extract(data,'$.createdAt') DESC LIMIT ? OFFSET ?", SPACES_PAGE + 1, offset);
        List<Space> page = rows.subList(0, Math.min(rows.size(), SPACES_PAGE));
        Map<String, Long> counts = SpaceViews.memberCounts(page.stream().map(Space::getId).toList());
        Map<String, Profile> owners = ProfileService.many(page.stream().map(Space::getOwner).toList());
        JsonArray list = new JsonArray();
        for (Space space : page) {
            JsonObject view = new JsonObject();
            view.addProperty("id", space.getId());
            view.addProperty("name", space.getName());
            view.addProperty("owner", space.getOwner());
            view.addProperty("ownerName", ProfileService.nameIn(owners, space.getOwner()));
            view.addProperty("memberCount", counts.getOrDefault(space.getId(), 0L));
            view.addProperty("channels", space.getChannels().size());
            view.addProperty("createdAt", space.getCreatedAt());
            list.add(view);
        }
        JsonObject answer = new JsonObject();
        answer.add("spaces", list);
        answer.addProperty("next", rows.size() > SPACES_PAGE ? offset + SPACES_PAGE : 0);
        return answer;
    }

    private static JsonObject deleteSpace(Session session, JsonObject frame) {
        SpaceService.destroy(session.id, Fields.text(frame, "space"), Fields.text(frame, "confirm"), true);
        return new JsonObject();
    }

    private static JsonObject audit(JsonObject frame) {
        JsonObject answer = new JsonObject();
        answer.add("entries", AuditLog.all(Fields.number(frame, "before", Long.MAX_VALUE)));
        return answer;
    }

    private static JsonObject settings() {
        JsonObject answer = new JsonObject();
        answer.add("settings", Settings.fullView());
        return answer;
    }

    private static JsonObject changeSettings(Session session, JsonObject frame) {
        List<String> changed = Settings.apply(frame);
        AuditLog.record(session.id, "admin.settings.set", "", String.join(", ", changed), "");
        Console.log("Server settings changed: %s", String.join(", ", changed));
        JsonObject event = new JsonObject();
        event.addProperty("t", "server.settings");
        event.add("settings", Settings.publicView());
        NetHub.toEveryone(event.toString());
        if (changed.contains("attachmentLimitBytes")) {
            Thread.startVirtualThread(AttachmentStore::enforceLimit);
        }
        return settings();
    }
}
