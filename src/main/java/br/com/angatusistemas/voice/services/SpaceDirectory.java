package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.utils.Ids;
import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The spaces this person is in, as the server last described them: what the interface renders, which channels are
 * conversations of theirs and which voice channels they may join. Kept in memory only and replaced whole, so readers on
 * any thread see one consistent picture. A stored view is never changed afterwards.
 *
 * @author Angatu Sistemas
 */
public final class SpaceDirectory {

    private static final int CONNECT_VOICE = 256;
    private static final int ALL_PERMISSIONS = 1023;
    private static final String VOICE = "voice";

    private static volatile Snapshot current = new Snapshot(Map.of(), Map.of());

    private SpaceDirectory() {
    }

    public static List<JsonObject> views() {
        return current.spaces().values().stream().map(Space::view).toList();
    }

    static Set<String> ids() {
        return current.spaces().keySet();
    }

    public static Optional<Channel> channel(String id) {
        return Optional.ofNullable(current.channels().get(id));
    }

    static Optional<Space> space(String id) {
        return Optional.ofNullable(current.spaces().get(id));
    }

    static Optional<Channel> voiceChannel(String id) {
        return channel(id).filter(Channel::voice);
    }

    static boolean mayConnect(String id) {
        return voiceChannel(id).filter(channel -> (channel.space().permissions() & CONNECT_VOICE) != 0).isPresent();
    }

    // Returns the channels that no longer exist.
    static synchronized Set<String> replace(Iterable<JsonElement> views) {
        Map<String, Space> spaces = new LinkedHashMap<>();
        for (JsonElement view : views) {
            if (view instanceof JsonObject object) {
                parse(object).ifPresent(space -> spaces.put(space.id(), space));
            }
        }
        return publish(spaces);
    }

    static synchronized Optional<Set<String>> put(JsonObject view) {
        return parse(view).map(space -> {
            Map<String, Space> spaces = new LinkedHashMap<>(current.spaces());
            spaces.put(space.id(), space);
            return publish(spaces);
        });
    }

    static synchronized Set<String> remove(String id) {
        Map<String, Space> spaces = new LinkedHashMap<>(current.spaces());
        return spaces.remove(id) == null ? Set.of() : publish(spaces);
    }

    // Others joining and leaving only send a notice: the count comes from the member list whenever one is read.
    static synchronized void memberCount(String id, int count) {
        Space space = current.spaces().get(id);
        if (space == null || Json.number(space.view(), "memberCount") == count) {
            return;
        }
        JsonObject view = space.view().deepCopy();
        view.addProperty("memberCount", count);
        put(view);
    }

    /* The members of a space who may take part in its voice channels, worked out from the answer to space.members. */
    static Set<String> allowedToConnect(Space space, Iterable<JsonElement> members) {
        Set<String> allowed = new HashSet<>();
        for (JsonElement element : members) {
            if (element instanceof JsonObject member) {
                String id = Json.text(member, "id");
                int permissions = space.owner().equals(id) ? ALL_PERMISSIONS : space.defaultPermissions();
                for (JsonElement role : Json.array(member, "roles")) {
                    permissions |= space.roles().getOrDefault(role.getAsString(), 0);
                }
                if ((permissions & CONNECT_VOICE) != 0) {
                    allowed.add(id);
                }
            }
        }
        return allowed;
    }

    private static Set<String> publish(Map<String, Space> spaces) {
        Map<String, Channel> channels = new HashMap<>();
        for (Space space : spaces.values()) {
            for (JsonElement element : Json.array(space.view(), "channels")) {
                if (element instanceof JsonObject channel && Ids.matches(Ids.CHANNEL, Json.text(channel, "id"))) {
                    channels.put(Json.text(channel, "id"), new Channel(Json.text(channel, "id"),
                            IdentityService.clean(Json.text(channel, "name")), VOICE.equals(Json.text(channel, "type")), space));
                }
            }
        }
        Set<String> gone = new HashSet<>(current.channels().keySet());
        gone.removeAll(channels.keySet());
        current = new Snapshot(Collections.unmodifiableMap(spaces), Map.copyOf(channels));
        return gone;
    }

    private static Optional<Space> parse(JsonObject view) {
        String id = Json.text(view, "id");
        if (!Ids.matches(Ids.SPACE, id)) {
            return Optional.empty();
        }
        Map<String, Integer> roles = new HashMap<>();
        for (JsonElement element : Json.array(view, "roles")) {
            if (element instanceof JsonObject role) {
                roles.put(Json.text(role, "id"), (int) Json.number(role, "permissions"));
            }
        }
        List<String> channels = new ArrayList<>();
        Json.array(view, "channels").forEach(element -> {
            if (element instanceof JsonObject channel) {
                channels.add(Json.text(channel, "id"));
            }
        });
        return Optional.of(new Space(id, IdentityService.clean(Json.text(view, "name"), 40), Json.text(view, "owner"),
                (int) Json.number(Json.object(view, "me"), "permissions"), (int) Json.number(view, "defaultPermissions"),
                Map.copyOf(roles), List.copyOf(channels), view));
    }

    public record Channel(String id, String name, boolean voice, Space space) {
    }

    public record Space(String id, String name, String owner, int permissions, int defaultPermissions,
                        Map<String, Integer> roles, List<String> channels, JsonObject view) {
    }

    private record Snapshot(Map<String, Space> spaces, Map<String, Channel> channels) {
    }
}
