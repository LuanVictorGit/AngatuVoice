package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceBan;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.entities.SpaceSilence;
import br.com.angatusistemas.voicerelay.services.SpaceAccess.Membership;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Spaces and their members: creating, changing and deleting them, invites, joining and leaving, and moderation. Each
 * change is checked and written in one transaction, then spread to whoever it concerns.
 *
 * @author Angatu Sistemas
 */
public final class SpaceService {

    private static final int MAX_OWNED = 20;
    private static final int MAX_JOINED = 50;
    private static final int MAX_MEMBERS = 500;
    private static final int MAX_BANS = 1000;
    private static final int MAX_NAME = 40;
    private static final int MAX_DESCRIPTION = 300;
    private static final int MAX_NICK = 32;
    private static final int MAX_REASON = 200;
    private static final int MAX_MUTE_MINUTES = 43_200;
    private static final int INVITE_BYTES = 18;
    private static final int MAX_INVITE = 64;
    private static final String BAD_INVITE = "Convite inválido ou expirado.";
    private static final String SPACES = Saveable.tableName(Space.class);
    private static final String MEMBERS = Saveable.tableName(SpaceMember.class);
    private static final String BANS = Saveable.tableName(SpaceBan.class);
    private static final String SILENCES = Saveable.tableName(SpaceSilence.class);

    private SpaceService() {
    }

    public static void start() {
        Saveable.createIndex(Space.class, "invite");
        Saveable.createIndex(Space.class, "owner");
        Saveable.createIndex(Space.class, "createdAt");
        Saveable.createIndex(SpaceMember.class, "space");
        Saveable.createIndex(SpaceMember.class, "person");
        Saveable.createIndex(SpaceBan.class, "space");
        Saveable.createIndex(SpaceSilence.class, "space");
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "space.list" -> list(session);
            case "space.create" -> create(session, frame);
            case "space.update" -> update(session, frame);
            case "space.media" -> media(session, frame);
            case "space.delete" -> delete(session, frame);
            case "space.invite" -> invite(session, frame);
            case "space.invite.reset" -> resetInvite(session, frame);
            case "space.preview" -> preview(session, frame);
            case "space.join" -> join(session, frame);
            case "space.leave" -> leave(session, frame);
            case "space.transfer" -> transfer(session, frame);
            case "space.members" -> members(session, frame);
            case "space.kick" -> expel(session, frame, false);
            case "space.ban" -> expel(session, frame, true);
            case "space.unban" -> unban(session, frame);
            case "space.mute" -> mute(session, frame);
            case "space.bans" -> bans(session, frame);
            case "space.audit" -> audit(session, frame);
            case "member.nick" -> nick(session, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    private static JsonObject list(Session session) {
        JsonObject answer = new JsonObject();
        answer.add("spaces", SpaceViews.listOf(session.id));
        return answer;
    }

    private static JsonObject create(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        if (Settings.onlyAdminsCreateSpaces() && !AdminService.powers(session.id)) {
            throw new Refusal("Neste servidor, só administradores criam servidores novos.");
        }
        String name = title(Fields.text(frame, "name"), MAX_NAME, "Dê um nome ao servidor, com até 40 caracteres.");
        String description = description(Fields.text(frame, "description"));
        Space space = new Space();
        space.setId("s_" + Ids.randomHex(8));
        space.setName(name);
        space.setDescription(description);
        space.setOwner(session.id);
        space.setInvite(Ids.randomToken(INVITE_BYTES));
        space.setCreatedAt(System.currentTimeMillis());
        space.setDefaultPermissions(Permissions.DEFAULT);
        space.setChannels(List.of(ChannelService.fresh("geral", Space.Channel.TEXT, 0), ChannelService.fresh("Voz", Space.Channel.VOICE, 1)));
        space.setRoles(List.of());
        Saveable.transaction(() -> {
            requireRoomToOwn(session.id, "Você já é dono de 20 servidores. Apague algum antes de criar outro.");
            requireRoomToJoin(session.id);
            space.save();
            newMember(space.getId(), session.id).save();
        });
        SpaceSync.joined(space.getId(), session.id);
        return view(session, space.getId());
    }

    private static JsonObject update(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String id = Fields.text(frame, "space");
        Optional<String> name = Fields.optionalText(frame, "name")
                .map(raw -> title(raw, MAX_NAME, "Dê um nome ao servidor, com até 40 caracteres."));
        Optional<String> description = Fields.optionalText(frame, "description").map(SpaceService::description);
        OptionalLong defaults = Fields.number(frame, "defaultPermissions");
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id, Permissions.MANAGE_SPACE);
            Space space = actor.space();
            name.ifPresent(space::setName);
            description.ifPresent(space::setDescription);
            if (defaults.isPresent()) {
                int wanted = RoleService.permissions(defaults.getAsLong());
                RoleService.requireHeld(actor, space.getDefaultPermissions() ^ wanted);
                space.setDefaultPermissions(wanted);
            }
            space.save();
            AuditLog.record(session.id, "space.update", id, space.getName(), id);
        });
        SpaceSync.changed(id, false);
        return view(session, id);
    }

    private static JsonObject media(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String id = Fields.text(frame, "space");
        String kind = Fields.text(frame, "kind");
        if (!MediaStore.ICON.equals(kind) && !MediaStore.BANNER.equals(kind)) {
            throw new Refusal("Tipo de imagem inválido.");
        }
        String media = Fields.optionalText(frame, "media").orElseThrow(() -> new Refusal("Escolha uma imagem."));
        List<String> released = Saveable.computeInTransaction(() -> {
            Space space = SpaceAccess.require(session.id, id, Permissions.MANAGE_SPACE).space();
            boolean icon = MediaStore.ICON.equals(kind);
            String old = icon ? space.getIcon() : space.getBanner();
            List<String> replaced = MediaStore.swap(old, media, session.id, kind);
            if (icon) {
                space.setIcon(media);
            } else {
                space.setBanner(media);
            }
            space.save();
            AuditLog.record(session.id, "space.media", id, icon ? "Ícone" : "Capa", id);
            return replaced;
        });
        MediaStore.deleteFiles(released);
        SpaceSync.changed(id, false);
        return view(session, id);
    }

    private static JsonObject delete(Session session, JsonObject frame) {
        destroy(session.id, Fields.text(frame, "space"), Fields.text(frame, "confirm"), AdminService.powers(session.id));
        return new JsonObject();
    }

    /* The space and its memberships go first, so nobody can write to it any more; its messages and files follow. */
    static void destroy(String actor, String spaceId, String confirmation, boolean administrator) {
        Removed removed = Saveable.computeInTransaction(() -> {
            if (!administrator && !SpaceAccess.require(actor, spaceId).owner()) {
                throw new Refusal("Só o dono pode apagar o servidor.");
            }
            Space space = Ids.matches(Ids.SPACE, spaceId) ? Saveable.findById(Space.class, spaceId) : null;
            if (space == null) {
                throw new Refusal("Servidor não encontrado.");
            }
            if (!space.getName().equals(confirmation)) {
                throw new Refusal("Para apagar, digite o nome do servidor exatamente como ele é.");
            }
            List<String> members = SpaceViews.membersOf(spaceId).stream().map(SpaceMember::getPerson).toList();
            Saveable.query(SpaceMember.class, "DELETE FROM " + MEMBERS + " WHERE json_extract(data,'$.space')=?", spaceId);
            Saveable.query(SpaceBan.class, "DELETE FROM " + BANS + " WHERE json_extract(data,'$.space')=?", spaceId);
            Saveable.query(SpaceSilence.class, "DELETE FROM " + SILENCES + " WHERE json_extract(data,'$.space')=?", spaceId);
            List<String> files = MediaStore.release(space.getIcon(), space.getBanner());
            space.delete();
            // An administrator's removal of someone else's space belongs to the server's own log.
            boolean own = space.getOwner().equals(actor);
            AuditLog.record(actor, own ? "space.delete" : "admin.space.delete", spaceId, space.getName(), own ? spaceId : "");
            return new Removed(members, space.getChannels().stream().map(Space.Channel::id).toList(), files);
        });
        SpaceSync.deleted(spaceId, removed.members());
        MediaStore.deleteFiles(removed.files());
        MessageStore.purge(removed.channels());
    }

    private static JsonObject invite(Session session, JsonObject frame) {
        Membership actor = SpaceAccess.require(session.id, Fields.text(frame, "space"), Permissions.INVITE);
        return inviteAnswer(actor.space().getInvite());
    }

    private static JsonObject resetInvite(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        String fresh = Ids.randomToken(INVITE_BYTES);
        Saveable.transaction(() -> {
            Space space = SpaceAccess.require(session.id, id, Permissions.MANAGE_SPACE).space();
            space.setInvite(fresh);
            space.save();
            AuditLog.record(session.id, "space.invite.reset", id, space.getName(), id);
        });
        return inviteAnswer(fresh);
    }

    private static JsonObject inviteAnswer(String invite) {
        JsonObject answer = new JsonObject();
        answer.addProperty("invite", invite);
        return answer;
    }

    private static Space invited(String invite) {
        List<Space> found = invite.isEmpty() || invite.length() > MAX_INVITE ? List.of() : Saveable.query(Space.class,
                "SELECT data FROM " + SPACES + " WHERE json_extract(data,'$.invite')=? LIMIT 1", invite);
        if (found.isEmpty()) {
            throw new Refusal(BAD_INVITE);
        }
        return found.getFirst();
    }

    private static JsonObject preview(Session session, JsonObject frame) {
        Space space = invited(Fields.text(frame, "invite"));
        JsonObject full = SpaceViews.shared(space, SpaceViews.memberCount(space.getId()));
        JsonObject preview = new JsonObject();
        for (String field : List.of("id", "name", "description", "icon", "banner", "memberCount")) {
            preview.add(field, full.get(field));
        }
        preview.addProperty("member", Saveable.exists(SpaceMember.class, SpaceMember.key(space.getId(), session.id)));
        JsonObject answer = new JsonObject();
        answer.add("preview", preview);
        return answer;
    }

    private static JsonObject join(Session session, JsonObject frame) {
        String invite = Fields.text(frame, "invite");
        boolean[] fresh = new boolean[1];
        String id = Saveable.computeInTransaction(() -> {
            String spaceId = invited(invite).getId();
            String key = SpaceMember.key(spaceId, session.id);
            if (!Saveable.exists(SpaceMember.class, key)) {
                if (Saveable.exists(SpaceBan.class, key)) {
                    throw new Refusal("Você foi banido deste servidor.");
                }
                if (SpaceViews.memberCount(spaceId) >= MAX_MEMBERS) {
                    throw new Refusal("Este servidor já tem 500 membros.");
                }
                requireRoomToJoin(session.id);
                SpaceMember member = newMember(spaceId, session.id);
                member.setMutedUntil(takeSilence(key));
                member.save();
                fresh[0] = true;
            }
            return spaceId;
        });
        if (fresh[0]) {
            SpaceSync.joined(id, session.id);
        }
        return view(session, id);
    }

    private static JsonObject leave(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id);
            if (actor.owner()) {
                throw new Refusal("O dono não pode sair do servidor. Transfira o servidor a outra pessoa ou apague-o.");
            }
            drop(actor);
        });
        SpaceSync.removed(id, session.id, "left");
        return new JsonObject();
    }

    private static JsonObject transfer(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        String person = Fields.text(frame, "person");
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id);
            if (!actor.owner()) {
                throw new Refusal("Só o dono pode transferir o servidor.");
            }
            if (session.id.equals(person)) {
                throw new Refusal("Você já é o dono do servidor.");
            }
            SpaceAccess.target(actor, person);
            requireRoomToOwn(person, "Essa pessoa já é dona de 20 servidores.");
            Space space = actor.space();
            space.setOwner(person);
            space.save();
            AuditLog.record(session.id, "space.transfer", person, space.getName(), id);
        });
        SpaceSync.changed(id, true);
        return new JsonObject();
    }

    private static JsonObject members(Session session, JsonObject frame) {
        Membership actor = SpaceAccess.require(session.id, Fields.text(frame, "space"));
        List<SpaceMember> rows = new ArrayList<>(SpaceViews.membersOf(actor.space().getId()));
        rows.sort(Comparator.comparingLong(SpaceMember::getJoinedAt));
        Map<String, Profile> profiles = ProfileService.many(rows.stream().map(SpaceMember::getPerson).toList());
        long now = System.currentTimeMillis();
        JsonArray list = new JsonArray();
        for (SpaceMember row : rows) {
            Profile profile = profiles.get(row.getPerson());
            JsonObject member = new JsonObject();
            member.addProperty("id", row.getPerson());
            member.addProperty("name", profile == null ? "Sem nome" : profile.getName());
            member.addProperty("nick", row.getNick() == null ? "" : row.getNick());
            JsonArray roles = new JsonArray();
            row.getRoles().forEach(roles::add);
            member.add("roles", roles);
            member.addProperty("joinedAt", row.getJoinedAt());
            member.addProperty("mutedUntil", row.getMutedUntil() > now ? row.getMutedUntil() : 0);
            member.addProperty("online", row.getPerson().equals(session.id) || NetHub.visible(row.getPerson()));
            list.add(member);
        }
        JsonObject answer = new JsonObject();
        answer.add("members", list);
        return answer;
    }

    // Kick and ban. A ban may also reach someone who is not a member, so they cannot come back with an invite.
    private static JsonObject expel(Session session, JsonObject frame, boolean ban) {
        String id = Fields.text(frame, "space");
        String person = Fields.text(frame, "person");
        String reason = reason(frame);
        boolean[] wasMember = new boolean[1];
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id, ban ? Permissions.BAN : Permissions.KICK);
            requireAnother(session, person);
            Optional<Membership> target = ban ? SpaceAccess.find(person, id) : Optional.of(SpaceAccess.target(actor, person));
            // Someone outside the space ranks like a member without roles.
            boolean allowed = target.map(actor::outranks)
                    .orElseGet(() -> !person.equals(actor.space().getOwner()) && actor.rank() > 0);
            if (!allowed) {
                throw new Refusal(SpaceAccess.OUTRANKED);
            }
            target.ifPresent(SpaceService::drop);
            wasMember[0] = target.isPresent();
            if (ban) {
                saveBan(id, person, reason, session.id);
            }
            AuditLog.record(session.id, ban ? "space.ban" : "space.kick", person, reason, id);
        });
        if (wasMember[0]) {
            SpaceSync.removed(id, person, ban ? "banned" : "kicked");
        }
        return new JsonObject();
    }

    // Inside the caller's transaction. Leaving, being expelled or banned ends the membership, never a silence still running.
    private static void drop(Membership membership) {
        SpaceMember member = membership.member();
        if (membership.mutedUntil() > 0) {
            SpaceSilence silence = new SpaceSilence();
            silence.setId(member.getId());
            silence.setSpace(member.getSpace());
            silence.setUntil(member.getMutedUntil());
            silence.save();
        }
        member.delete();
    }

    // Inside the caller's transaction: until when someone coming back stays silent, 0 when nothing is left of it.
    private static long takeSilence(String key) {
        SpaceSilence silence = Saveable.findById(SpaceSilence.class, key);
        if (silence == null) {
            return 0;
        }
        silence.delete();
        return silence.getUntil() > System.currentTimeMillis() ? silence.getUntil() : 0;
    }

    private static void saveBan(String spaceId, String person, String reason, String by) {
        String key = SpaceMember.key(spaceId, person);
        if (!Saveable.exists(SpaceBan.class, key) && Saveable.query(Count.class, "SELECT json_object('n',COUNT(*)) AS data FROM " + BANS
                + " WHERE json_extract(data,'$.space')=?", spaceId).getFirst().n() >= MAX_BANS) {
            throw new Refusal("A lista de banidos deste servidor está cheia.");
        }
        SpaceBan row = new SpaceBan();
        row.setId(key);
        row.setSpace(spaceId);
        row.setPerson(person);
        row.setReason(reason);
        row.setBy(by);
        row.setAt(System.currentTimeMillis());
        row.save();
    }

    private static JsonObject unban(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        String person = Fields.text(frame, "person");
        Saveable.transaction(() -> {
            SpaceAccess.require(session.id, id, Permissions.BAN);
            if (!Ids.matches(Ids.PERSON, person) || !Saveable.deleteById(SpaceBan.class, SpaceMember.key(id, person))) {
                throw new Refusal("Essa pessoa não está banida deste servidor.");
            }
            AuditLog.record(session.id, "space.unban", person, "", id);
        });
        return new JsonObject();
    }

    private static JsonObject mute(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        String person = Fields.text(frame, "person");
        long minutes = Math.clamp(Fields.number(frame, "minutes").orElseThrow(() -> new Refusal("Informe por quantos minutos.")),
                0, MAX_MUTE_MINUTES);
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id, Permissions.MUTE);
            requireAnother(session, person);
            Membership target = SpaceAccess.target(actor, person);
            if (!actor.outranks(target)) {
                throw new Refusal(SpaceAccess.OUTRANKED);
            }
            target.member().setMutedUntil(minutes == 0 ? 0 : System.currentTimeMillis() + minutes * 60_000);
            target.member().save();
            AuditLog.record(session.id, "space.mute", person, minutes == 0 ? "Silêncio retirado" : minutes + " min", id);
        });
        SpaceSync.memberChanged(id, person);
        return new JsonObject();
    }

    private static JsonObject bans(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        SpaceAccess.require(session.id, id, Permissions.BAN);
        List<SpaceBan> rows = new ArrayList<>(Saveable.query(SpaceBan.class,
                "SELECT data FROM " + BANS + " WHERE json_extract(data,'$.space')=? LIMIT ?", id, MAX_BANS));
        rows.sort(Comparator.comparingLong(SpaceBan::getAt).reversed());
        List<String> people = new ArrayList<>(rows.size() * 2);
        rows.forEach(row -> {
            people.add(row.getPerson());
            people.add(row.getBy());
        });
        Map<String, Profile> profiles = ProfileService.many(people);
        JsonArray list = new JsonArray();
        for (SpaceBan row : rows) {
            JsonObject ban = new JsonObject();
            ban.addProperty("id", row.getPerson());
            ban.addProperty("name", ProfileService.nameIn(profiles, row.getPerson()));
            ban.addProperty("reason", row.getReason());
            ban.addProperty("by", row.getBy());
            ban.addProperty("byName", ProfileService.nameIn(profiles, row.getBy()));
            ban.addProperty("at", row.getAt());
            list.add(ban);
        }
        JsonObject answer = new JsonObject();
        answer.add("bans", list);
        return answer;
    }

    private static JsonObject audit(Session session, JsonObject frame) {
        String id = Fields.text(frame, "space");
        SpaceAccess.require(session.id, id, Permissions.MANAGE_SPACE);
        JsonObject answer = new JsonObject();
        answer.add("entries", AuditLog.ofSpace(id, Fields.number(frame, "before", Long.MAX_VALUE)));
        return answer;
    }

    private static JsonObject nick(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String id = Fields.text(frame, "space");
        String wanted = Fields.optionalText(frame, "person").filter(p -> !p.isEmpty()).orElse(session.id);
        String nick = TextRules.line(Fields.optionalText(frame, "nick").orElseThrow(() -> new Refusal("Informe o apelido.")));
        if (nick.length() > MAX_NICK) {
            throw new Refusal("O apelido pode ter até 32 caracteres.");
        }
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, id);
            Membership target = actor;
            if (!wanted.equals(session.id)) {
                if (!actor.can(Permissions.MANAGE_ROLES) && !actor.can(Permissions.KICK)) {
                    throw new Refusal(SpaceAccess.NO_PERMISSION);
                }
                target = SpaceAccess.target(actor, wanted);
                if (!actor.outranks(target)) {
                    throw new Refusal(SpaceAccess.OUTRANKED);
                }
                AuditLog.record(session.id, "member.nick", wanted, nick, id);
            } else if (actor.mutedUntil() > 0) {
                throw new Refusal("Você foi silenciado neste servidor e não pode mudar o apelido por enquanto.");
            }
            target.member().setNick(nick);
            target.member().save();
        });
        SpaceSync.memberChanged(id, wanted);
        return view(session, id);
    }

    private static JsonObject view(Session session, String spaceId) {
        JsonObject answer = new JsonObject();
        answer.add("space", SpaceViews.of(SpaceAccess.require(session.id, spaceId)));
        return answer;
    }

    private static SpaceMember newMember(String spaceId, String person) {
        SpaceMember member = new SpaceMember();
        member.setId(SpaceMember.key(spaceId, person));
        member.setSpace(spaceId);
        member.setPerson(person);
        member.setRoles(List.of());
        member.setNick("");
        member.setJoinedAt(System.currentTimeMillis());
        return member;
    }

    private static void requireRoomToOwn(String person, String refusal) {
        long owned = Saveable.query(Count.class, "SELECT json_object('n',COUNT(*)) AS data FROM " + SPACES
                + " WHERE json_extract(data,'$.owner')=?", person).getFirst().n();
        if (owned >= MAX_OWNED) {
            throw new Refusal(refusal);
        }
    }

    private static void requireRoomToJoin(String person) {
        long joined = Saveable.query(Count.class, "SELECT json_object('n',COUNT(*)) AS data FROM " + MEMBERS
                + " WHERE json_extract(data,'$.person')=?", person).getFirst().n();
        if (joined >= MAX_JOINED) {
            throw new Refusal("Você já participa de 50 servidores. Saia de algum antes de entrar em outro.");
        }
    }

    private static void requireAnother(Session session, String person) {
        if (!Ids.matches(Ids.PERSON, person)) {
            throw new Refusal("Pessoa inválida.");
        }
        if (person.equals(session.id)) {
            throw new Refusal("Você não pode fazer isso com você mesmo.");
        }
    }

    // A one-line name that must be there and fit.
    static String title(String raw, int max, String refusal) {
        String title = TextRules.line(raw);
        if (title.isEmpty() || title.length() > max) {
            throw new Refusal(refusal);
        }
        return title;
    }

    private static String description(String raw) {
        String description = TextRules.clean(raw);
        if (description.length() > MAX_DESCRIPTION) {
            throw new Refusal("A descrição pode ter até 300 caracteres.");
        }
        return description;
    }

    private static String reason(JsonObject frame) {
        return TextRules.truncate(TextRules.line(Fields.text(frame, "reason")), MAX_REASON);
    }

    private record Removed(List<String> members, List<String> channels, List<String> files) {
    }

    private record Count(long n) {
    }
}
