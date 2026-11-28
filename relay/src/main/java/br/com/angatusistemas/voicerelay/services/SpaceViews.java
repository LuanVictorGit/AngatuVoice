package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.services.SpaceAccess.Membership;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Spaces as an app sees them, and the batched reads behind those views: one query for many spaces, never one each. The
 * invite is never part of a view; it is asked for by itself, by someone allowed to.
 *
 * @author Angatu Sistemas
 */
public final class SpaceViews {

    private static final String SPACES = Saveable.tableName(Space.class);
    private static final String MEMBERS = Saveable.tableName(SpaceMember.class);

    private SpaceViews() {
    }

    static List<Space> spaces(Collection<String> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return Saveable.query(Space.class, "SELECT data FROM " + SPACES + " WHERE id IN (" + MessageStore.placeholders(ids.size()) + ")",
                ids.toArray());
    }

    static List<SpaceMember> membershipsOf(String person) {
        return Saveable.query(SpaceMember.class, "SELECT data FROM " + MEMBERS + " WHERE json_extract(data,'$.person')=?", person);
    }

    static List<SpaceMember> membersOf(String spaceId) {
        return Saveable.query(SpaceMember.class, "SELECT data FROM " + MEMBERS + " WHERE json_extract(data,'$.space')=?", spaceId);
    }

    static Map<String, Long> memberCounts(Collection<String> spaceIds) {
        Map<String, Long> counts = new HashMap<>();
        if (!spaceIds.isEmpty()) {
            Saveable.query(Count.class, "SELECT json_object('space',json_extract(data,'$.space'),'n',COUNT(*)) AS data FROM " + MEMBERS
                    + " WHERE json_extract(data,'$.space') IN (" + MessageStore.placeholders(spaceIds.size())
                    + ") GROUP BY json_extract(data,'$.space')", spaceIds.toArray())
                    .forEach(count -> counts.put(count.space(), count.n()));
        }
        return counts;
    }

    static long memberCount(String spaceId) {
        return memberCounts(List.of(spaceId)).getOrDefault(spaceId, 0L);
    }

    // Every space of a person, in the order they joined, each with its own "me".
    static JsonArray listOf(String person) {
        List<SpaceMember> memberships = new ArrayList<>(membershipsOf(person));
        memberships.sort(Comparator.comparingLong(SpaceMember::getJoinedAt));
        List<String> ids = memberships.stream().map(SpaceMember::getSpace).toList();
        Map<String, Space> byId = new HashMap<>();
        spaces(ids).forEach(space -> byId.put(space.getId(), space));
        Map<String, Long> counts = memberCounts(ids);
        JsonArray list = new JsonArray();
        for (SpaceMember member : memberships) {
            Space space = byId.get(member.getSpace());
            if (space != null) {
                JsonObject view = shared(space, counts.getOrDefault(space.getId(), 0L));
                view.add("me", me(new Membership(space, member)));
                list.add(view);
            }
        }
        return list;
    }

    static JsonObject of(Membership membership) {
        JsonObject view = shared(membership.space(), memberCount(membership.space().getId()));
        view.add("me", me(membership));
        return view;
    }

    // Everything about a space that is the same for all of its members.
    static JsonObject shared(Space space, long memberCount) {
        JsonObject view = new JsonObject();
        view.addProperty("id", space.getId());
        view.addProperty("name", space.getName());
        view.addProperty("description", space.getDescription() == null ? "" : space.getDescription());
        view.addProperty("owner", space.getOwner());
        view.addProperty("icon", space.getIcon() == null ? "" : space.getIcon());
        view.addProperty("banner", space.getBanner() == null ? "" : space.getBanner());
        view.addProperty("createdAt", space.getCreatedAt());
        view.addProperty("defaultPermissions", space.getDefaultPermissions());
        JsonArray channels = new JsonArray();
        space.getChannels().stream().sorted(Comparator.comparingInt(Space.Channel::position)).forEach(channel -> {
            JsonObject c = new JsonObject();
            c.addProperty("id", channel.id());
            c.addProperty("name", channel.name());
            c.addProperty("type", channel.type());
            c.addProperty("category", channel.category());
            c.addProperty("topic", channel.topic());
            c.addProperty("readOnly", channel.readOnly());
            c.addProperty("position", channel.position());
            channels.add(c);
        });
        view.add("channels", channels);
        JsonArray roles = new JsonArray();
        space.getRoles().stream().sorted(Comparator.comparingInt(Space.Role::position).reversed()).forEach(role -> {
            JsonObject r = new JsonObject();
            r.addProperty("id", role.id());
            r.addProperty("name", role.name());
            r.addProperty("color", role.color());
            r.addProperty("permissions", role.permissions());
            r.addProperty("position", role.position());
            roles.add(r);
        });
        view.add("roles", roles);
        view.addProperty("memberCount", memberCount);
        return view;
    }

    static JsonObject me(Membership membership) {
        JsonObject me = new JsonObject();
        me.addProperty("permissions", membership.permissions());
        JsonArray roles = new JsonArray();
        membership.member().getRoles().forEach(roles::add);
        me.add("roles", roles);
        me.addProperty("nick", membership.member().getNick() == null ? "" : membership.member().getNick());
        me.addProperty("mutedUntil", membership.mutedUntil());
        return me;
    }

    private record Count(String space, long n) {
    }
}
