package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.utils.Ids;
import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The requests the interface may send on to the server about spaces, profiles, search, reports and the administrator's
 * panel. The list is closed and each request takes only its own fields, checked in type and size: nothing else the page
 * sends reaches the server. Permissions are the server's to decide.
 *
 * @author Angatu Sistemas
 */
public final class NetBridge {

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern WHOLE = Pattern.compile("-?[0-9]{1,18}");
    private static final Map<String, List<Field>> REQUESTS = requests();

    private NetBridge() {
    }

    public static boolean known(String type) {
        return REQUESTS.containsKey(type);
    }

    /* The frame to send: only the fields of this kind of request. Whatever does not fit throws before anything is sent. */
    public static JsonObject frame(String type, JsonObject body) {
        List<Field> fields = REQUESTS.get(type);
        if (fields == null) {
            throw new IllegalArgumentException("unknown request " + type);
        }
        JsonObject frame = new JsonObject();
        frame.addProperty("t", type);
        for (Field field : fields) {
            JsonElement value = body.get(field.name());
            if (value != null && !value.isJsonNull()) {
                field.rule().read(value).ifPresent(accepted -> frame.add(field.name(), accepted));
            }
        }
        return frame;
    }

    /* The server's answer without its envelope, messages and reports named the way the interface names conversations. */
    public static JsonObject forward(JsonObject frame) {
        if (!PeerNetwork.connected()) {
            throw new PeerNetwork.Offline();
        }
        ServerInfo.requireModern();
        String type = frame.get("t").getAsString();
        String space = Json.text(frame, "space");
        JsonObject answer = PeerNetwork.request(frame);
        answer.remove("t");
        answer.remove("r");
        answer.remove("ok");
        if (answer.get("messages") instanceof JsonArray messages) {
            JsonArray views = new JsonArray(messages.size());
            messages.forEach(message -> views.add(ChatService.forInterface(message.getAsJsonObject())));
            answer.add("messages", views);
        }
        if (answer.get("reports") instanceof JsonArray reports) {
            JsonArray views = new JsonArray(reports.size());
            reports.forEach(report -> views.add(ChatService.reportForInterface(report.getAsJsonObject())));
            answer.add("reports", views);
        }
        if (answer.get("report") instanceof JsonObject report) {
            answer.add("report", ChatService.reportForInterface(report));
        }
        if ("space.members".equals(type) && answer.get("members") instanceof JsonArray members) {
            SpaceDirectory.memberCount(space, members.size());
        }
        return answer;
    }

    // Sizes are generous next to the server's own limits, so that its words reach the person; they bound the frame.
    private static Map<String, List<Field>> requests() {
        Field space = new Field("space", id(Ids.SPACE));
        Field channel = new Field("channel", id(Ids.CHANNEL));
        Field role = new Field("role", id(Ids.ROLE));
        Field person = new Field("person", id(Ids.PERSON));
        Field name = new Field("name", text(160));
        Field description = new Field("description", text(1_200));
        Field reason = new Field("reason", text(2_000));
        Field confirm = new Field("confirm", text(200));
        Field invite = new Field("invite", text(200));
        Field before = new Field("before", whole());
        Field offset = new Field("offset", whole());
        Field permissions = new Field("permissions", whole());
        Field color = new Field("color", text(16));
        Field category = new Field("category", text(128));
        Field topic = new Field("topic", text(800));
        Field readOnly = new Field("readOnly", flag());
        Map<String, List<Field>> all = new HashMap<>();
        all.put("space.list", List.of());
        all.put("space.create", List.of(name, description));
        all.put("space.update", List.of(space, name, description, new Field("defaultPermissions", whole())));
        all.put("space.media", List.of(space, new Field("kind", text(16)), new Field("media", picture())));
        all.put("space.delete", List.of(space, confirm));
        all.put("space.invite", List.of(space));
        all.put("space.invite.reset", List.of(space));
        all.put("space.preview", List.of(invite));
        all.put("space.join", List.of(invite));
        all.put("space.leave", List.of(space));
        all.put("space.transfer", List.of(space, person));
        all.put("space.members", List.of(space));
        all.put("space.kick", List.of(space, person, reason));
        all.put("space.ban", List.of(space, person, reason));
        all.put("space.unban", List.of(space, person));
        all.put("space.mute", List.of(space, person, new Field("minutes", whole())));
        all.put("space.bans", List.of(space));
        all.put("space.audit", List.of(space, before));
        all.put("member.nick", List.of(space, person, new Field("nick", text(128))));
        all.put("member.roles", List.of(space, person, new Field("roles", ids(Ids.ROLE, 64))));
        all.put("channel.create", List.of(space, name, new Field("type", text(16)), category, topic, readOnly));
        all.put("channel.update", List.of(space, channel, name, category, topic, readOnly));
        all.put("channel.delete", List.of(space, channel));
        all.put("channel.reorder", List.of(space, new Field("channels", ids(Ids.CHANNEL, 64))));
        all.put("role.create", List.of(space, name, color, permissions));
        all.put("role.update", List.of(space, role, name, color, permissions));
        all.put("role.delete", List.of(space, role));
        all.put("role.reorder", List.of(space, new Field("roles", ids(Ids.ROLE, 64))));
        all.put("profile.get", List.of(new Field("id", id(Ids.PERSON))));
        all.put("profile.many", List.of(new Field("ids", ids(Ids.PERSON, 100))));
        all.put("profile.set", List.of(new Field("bio", text(760)), new Field("statusText", text(512)), new Field("status", text(16)),
                new Field("accent", text(16)), new Field("avatar", picture()), new Field("banner", picture())));
        all.put("chat.search", List.of(new Field("q", text(200)), new Field("chat", id(Ids.CHAT)), new Field("from", id(Ids.PERSON)),
                before, new Field("limit", whole())));
        all.put("chat.forward", List.of(new Field("id", id(Ids.MESSAGE)), new Field("chats", ids(Ids.CHAT, 16)),
                new Field("nonce", id(NONCE))));
        all.put("report.create", List.of(new Field("message", id(Ids.MESSAGE)), person, reason));
        all.put("admin.overview", List.of());
        all.put("admin.people", List.of(new Field("q", text(200)), offset));
        all.put("admin.spaces", List.of(offset));
        all.put("admin.space.delete", List.of(space, confirm));
        all.put("admin.audit", List.of(before));
        all.put("admin.settings.get", List.of());
        all.put("admin.settings.set", List.of(new Field("motd", text(2_000)), new Field("spaceCreation", text(16)),
                new Field("maxUploadBytes", whole()), new Field("attachmentLimitBytes", whole()),
                new Field("mediaLimitBytes", whole()), new Field("sendsPerTenSeconds", whole())));
        all.put("admin.reports", List.of(new Field("status", text(16)), offset));
        all.put("admin.report.resolve", List.of(new Field("id", id(Ids.MESSAGE)), new Field("status", text(16)),
                new Field("note", text(2_000))));
        return Map.copyOf(all);
    }

    private static Rule text(int max) {
        return value -> Optional.of(string(value, max));
    }

    // An empty id means "not given": the page leaves a choice blank, and the server says what is missing in its own words.
    private static Rule id(Pattern pattern) {
        return value -> {
            String id = string(value, 100).getAsString();
            if (id.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new JsonPrimitive(matching(pattern, id)));
        };
    }

    // An empty picture means "take it away".
    private static Rule picture() {
        return value -> {
            String id = string(value, 64).getAsString();
            return Optional.of(new JsonPrimitive(id.isEmpty() ? id : matching(Ids.MEDIA, id)));
        };
    }

    private static Rule ids(Pattern pattern, int max) {
        return value -> {
            if (!(value instanceof JsonArray list) || list.size() > max) {
                throw new IllegalArgumentException("not a short list");
            }
            JsonArray accepted = new JsonArray(list.size());
            list.forEach(item -> accepted.add(matching(pattern, string(item, 100).getAsString())));
            return Optional.of(accepted);
        };
    }

    private static Rule whole() {
        return value -> {
            if (!(value instanceof JsonPrimitive number) || !number.isNumber() || !WHOLE.matcher(number.getAsString()).matches()) {
                throw new IllegalArgumentException("not a whole number");
            }
            return Optional.of(new JsonPrimitive(Long.parseLong(number.getAsString())));
        };
    }

    private static Rule flag() {
        return value -> {
            if (!(value instanceof JsonPrimitive flag) || !flag.isBoolean()) {
                throw new IllegalArgumentException("not true or false");
            }
            return Optional.of(new JsonPrimitive(flag.getAsBoolean()));
        };
    }

    private static JsonPrimitive string(JsonElement value, int max) {
        if (!(value instanceof JsonPrimitive text) || !text.isString() || text.getAsString().length() > max) {
            throw new IllegalArgumentException("not a short text");
        }
        return text;
    }

    private static String matching(Pattern pattern, String value) {
        if (!pattern.matcher(value).matches()) {
            throw new IllegalArgumentException("not an id");
        }
        return value;
    }

    private record Field(String name, Rule rule) {
    }

    @FunctionalInterface
    private interface Rule {
        Optional<JsonElement> read(JsonElement value);
    }
}
