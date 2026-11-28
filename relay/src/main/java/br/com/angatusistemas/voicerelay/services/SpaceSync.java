package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.services.SpaceAccess.Membership;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps what each live connection may reach in step with the stored memberships, and tells the apps what changed. The
 * memberships are read and applied inside one transaction, which the single writer orders, so a person removed from a
 * space loses its channels at once; the events go out afterwards, one publication at a time, so an older view never
 * arrives after a newer one.
 *
 * @author Angatu Sistemas
 */
public final class SpaceSync {

    private static final ReentrantLock PUBLICATION = new ReentrantLock(true);

    private SpaceSync() {
    }

    // For a connection being accepted, inside the caller's transaction.
    static void seatAll(Session session) {
        List<SpaceMember> memberships = SpaceViews.membershipsOf(session.id);
        Map<String, Space> spaces = new HashMap<>();
        SpaceViews.spaces(memberships.stream().map(SpaceMember::getSpace).toList()).forEach(space -> spaces.put(space.getId(), space));
        for (SpaceMember member : memberships) {
            Space space = spaces.get(member.getSpace());
            if (space != null) {
                seat(session, new Membership(space, member));
            }
        }
    }

    // The welcome carries the person's spaces, so it takes its turn among the publications.
    static void welcome(Session session, JsonObject welcome) {
        publish(() -> {
            if (session.modern()) {
                welcome.add("spaces", SpaceViews.listOf(session.id));
            }
            session.send(welcome.toString());
        });
    }

    /* The space itself changed (name, channels, roles, owner): every member online receives it with their own "me". */
    static void changed(String spaceId, boolean membersToo) {
        publish(() -> {
            Room room = reseat(spaceId);
            if (room.space() == null) {
                return;
            }
            sendViews(room, room.inside());
            if (membersToo) {
                sendMembers(spaceId, room.inside());
            }
        });
    }

    // Something about one member changed: their own view, and the member list for everyone.
    static void memberChanged(String spaceId, String person) {
        publish(() -> {
            Room room = reseat(spaceId);
            if (room.space() == null) {
                return;
            }
            sendViews(room, room.of(person));
            sendMembers(spaceId, room.inside());
        });
    }

    static void joined(String spaceId, String person) {
        Set<String> members = new HashSet<>();
        publish(() -> {
            Room room = reseat(spaceId);
            if (room.space() == null) {
                return;
            }
            members.addAll(room.members().keySet());
            sendViews(room, room.of(person));
            sendMembers(spaceId, room.inside());
        });
        // Outside the publication: presence has its own turns, and the two are never held together this way round.
        NetHub.reintroduce(person, members);
    }

    // Left, kicked or banned: the person loses the space and the others stop seeing them as part of it.
    static void removed(String spaceId, String person, String reason) {
        Set<String> members = new HashSet<>();
        publish(() -> {
            Room room = reseat(spaceId);
            members.addAll(room.members().keySet());
            NetHub.toPerson(person, removal(spaceId, reason), null);
            sendMembers(spaceId, room.inside());
        });
        NetHub.reintroduce(person, members);
    }

    static void deleted(String spaceId, Collection<String> members) {
        publish(() -> {
            reseat(spaceId);
            String notice = removal(spaceId, "deleted");
            members.forEach(person -> NetHub.toPerson(person, notice, null));
        });
    }

    private static void publish(Runnable publication) {
        PUBLICATION.lock();
        try {
            publication.run();
        } finally {
            PUBLICATION.unlock();
        }
    }

    private static Room reseat(String spaceId) {
        return Saveable.computeInTransaction(() -> {
            Space space = Saveable.findById(Space.class, spaceId);
            Map<String, SpaceMember> members = new HashMap<>();
            if (space != null) {
                SpaceViews.membersOf(spaceId).forEach(member -> members.put(member.getPerson(), member));
            }
            List<Session> inside = new ArrayList<>();
            NetHub.forEachSession(session -> {
                SpaceMember member = members.get(session.id);
                if (member != null) {
                    seat(session, new Membership(space, member));
                    inside.add(session);
                } else if (session.spaces.contains(spaceId)) {
                    session.channels.values().removeIf(seat -> seat.space().equals(spaceId));
                    session.spaces.remove(spaceId);
                }
            });
            return new Room(space, members, inside);
        });
    }

    /* New channels go in before stale ones come out, so a message arriving meanwhile still finds the channels that stay. */
    private static void seat(Session session, Membership membership) {
        String spaceId = membership.space().getId();
        boolean talks = membership.can(Permissions.CONNECT_VOICE);
        Set<String> kept = new HashSet<>();
        for (Space.Channel channel : membership.space().getChannels()) {
            session.channels.put(channel.id(), new Session.Seat(spaceId, talks && channel.voice()));
            kept.add(channel.id());
        }
        session.channels.entrySet().removeIf(e -> e.getValue().space().equals(spaceId) && !kept.contains(e.getKey()));
        session.spaces.add(spaceId);
    }

    /* The shared part is written once and each member's "me" is appended to it: a full space costs one serialization, not 500. */
    private static void sendViews(Room room, List<Session> to) {
        if (to.isEmpty()) {
            return;
        }
        String shared = SpaceViews.shared(room.space(), room.members().size()).toString();
        String head = "{\"t\":\"space.update\",\"space\":" + shared.substring(0, shared.length() - 1) + ",\"me\":";
        Map<String, String> frames = new HashMap<>();
        for (Session session : to) {
            if (session.modern()) {
                session.send(frames.computeIfAbsent(session.id,
                        person -> head + SpaceViews.me(new Membership(room.space(), room.members().get(person))) + "}}"));
            }
        }
    }

    private static void sendMembers(String spaceId, List<Session> to) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "space.members");
        event.addProperty("space", spaceId);
        String json = event.toString();
        to.stream().filter(Session::modern).forEach(session -> session.send(json));
    }

    private static String removal(String spaceId, String reason) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "space.remove");
        event.addProperty("id", spaceId);
        event.addProperty("reason", reason);
        return event.toString();
    }

    private record Room(Space space, Map<String, SpaceMember> members, List<Session> inside) {

        List<Session> of(String person) {
            return inside.stream().filter(session -> session.id.equals(person)).toList();
        }
    }
}
