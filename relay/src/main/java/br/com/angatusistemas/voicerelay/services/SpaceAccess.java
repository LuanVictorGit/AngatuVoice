package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import java.util.Optional;

/**
 * Who may do what in a space, read from the database at the moment of the request: permissions, rank, silence, and the
 * rules a message sent to one of its channels must pass.
 *
 * @author Angatu Sistemas
 */
public final class SpaceAccess {

    static final String NOT_MEMBER = "Você não participa deste servidor.";
    static final String NO_PERMISSION = "Você não tem permissão para isso.";
    static final String OUTRANKED = "Você só pode agir sobre quem tem um cargo abaixo do seu.";
    private static final String NOT_IN_CHAT = "Você não participa desta conversa.";
    private static final String MUTED = "Você foi silenciado neste servidor e não pode enviar, editar nem reagir por enquanto.";

    private SpaceAccess() {
    }

    static Optional<Membership> find(String person, String spaceId) {
        if (!Ids.matches(Ids.SPACE, spaceId)) {
            return Optional.empty();
        }
        SpaceMember member = Saveable.findById(SpaceMember.class, SpaceMember.key(spaceId, person));
        if (member == null) {
            return Optional.empty();
        }
        Space space = Saveable.findById(Space.class, spaceId);
        return space == null ? Optional.empty() : Optional.of(new Membership(space, member));
    }

    // A space that does not exist and one the person is not in are answered alike.
    static Membership require(String person, String spaceId) {
        return find(person, spaceId).orElseThrow(() -> new Refusal(NOT_MEMBER));
    }

    static Membership require(String person, String spaceId, int permission) {
        Membership membership = require(person, spaceId);
        if (!membership.can(permission)) {
            throw new Refusal(NO_PERMISSION);
        }
        return membership;
    }

    // The member of the same space an action is aimed at.
    static Membership target(Membership actor, String person) {
        return find(person, actor.space().getId()).orElseThrow(() -> new Refusal("Essa pessoa não participa do servidor."));
    }

    private static Optional<Membership> inChannel(Session session, String channel) {
        Session.Seat seat = session.channels.get(channel);
        return seat == null ? Optional.empty()
                : find(session.id, seat.space()).filter(membership -> membership.space().channel(channel) != null);
    }

    // Writing to a channel: a member, not silenced there, allowed to send and, in a read-only channel, to moderate it.
    static void requireWrite(Session session, String chat) {
        if (!Ids.matches(Ids.CHANNEL, chat)) {
            return;
        }
        Membership membership = requireUnmuted(session, chat);
        if (!membership.can(Permissions.SEND)) {
            throw new Refusal("Você não tem permissão para enviar mensagens neste servidor.");
        }
        if (membership.space().channel(chat).readOnly() && !membership.can(Permissions.MANAGE_MESSAGES)) {
            throw new Refusal("Este canal é só de leitura.");
        }
    }

    // Speaking at all, as a reaction does: a member of the channel's space who is not silenced there.
    static Membership requireUnmuted(Session session, String channel) {
        Membership membership = inChannel(session, channel).orElseThrow(() -> new Refusal(NOT_IN_CHAT));
        if (membership.mutedUntil() > 0) {
            throw new Refusal(MUTED);
        }
        return membership;
    }

    static boolean moderates(Session session, String chat) {
        return inChannel(session, chat)
                .filter(m -> m.mutedUntil() == 0 && m.can(Permissions.MANAGE_MESSAGES))
                .isPresent();
    }

    static boolean ownsSpaceOf(Session session, String channel, String person) {
        return inChannel(session, channel).filter(m -> m.space().getOwner().equals(person)).isPresent();
    }

    static String spaceOf(Session session, String chat) {
        Session.Seat seat = session.channels.get(chat);
        return seat == null ? "" : seat.space();
    }

    record Membership(Space space, SpaceMember member) {

        boolean owner() {
            return member.getPerson().equals(space.getOwner());
        }

        int permissions() {
            if (owner()) {
                return Permissions.ALL;
            }
            int permissions = space.getDefaultPermissions();
            for (String roleId : member.getRoles()) {
                Space.Role role = space.role(roleId);
                if (role != null) {
                    permissions |= role.permissions();
                }
            }
            return permissions & Permissions.ALL;
        }

        boolean can(int permission) {
            return Permissions.has(permissions(), permission);
        }

        // The height of the highest role held: 0 without any, above everything for the owner.
        int rank() {
            if (owner()) {
                return Integer.MAX_VALUE;
            }
            int rank = 0;
            for (String roleId : member.getRoles()) {
                Space.Role role = space.role(roleId);
                if (role != null) {
                    rank = Math.max(rank, role.position());
                }
            }
            return rank;
        }

        boolean outranks(Membership other) {
            return !other.owner() && rank() > other.rank();
        }

        long mutedUntil() {
            return member.getMutedUntil() > System.currentTimeMillis() ? member.getMutedUntil() : 0;
        }
    }
}
