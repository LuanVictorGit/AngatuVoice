package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Space;
import br.com.angatusistemas.voicerelay.entities.SpaceMember;
import br.com.angatusistemas.voicerelay.services.SpaceAccess.Membership;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.Permissions;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Roles and who holds them. The hierarchy is enforced here: a person only touches roles below their own highest one,
 * only members ranked below them, and never grants or takes away a permission they do not hold themselves.
 *
 * @author Angatu Sistemas
 */
public final class RoleService {

    private static final int MAX_ROLES = 20;
    private static final int MAX_NAME = 32;
    private static final String BAD_NAME = "Dê um nome ao cargo, com até 32 caracteres.";
    private static final String BAD_COLOR = "Escolha uma cor no formato #rrggbb.";
    private static final String UNKNOWN = "Cargo não encontrado.";
    private static final String ROLE_ABOVE = "Você só pode mexer em cargos abaixo do seu cargo mais alto.";

    private RoleService() {
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "role.create" -> create(session, frame);
            case "role.update" -> update(session, frame);
            case "role.delete" -> delete(session, frame);
            case "role.reorder" -> reorder(session, frame);
            case "member.roles" -> assign(session, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    static int permissions(long value) {
        if (value < 0 || value > Permissions.ALL) {
            throw new Refusal("Permissões inválidas.");
        }
        return (int) value;
    }

    // Granting and revoking alike need the permission itself.
    static void requireHeld(Membership actor, int changed) {
        if ((changed & ~actor.permissions()) != 0) {
            throw new Refusal("Você não pode dar nem tirar uma permissão que você não tem.");
        }
    }

    private static JsonObject create(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String name = SpaceService.title(Fields.text(frame, "name"), MAX_NAME, BAD_NAME);
        String color = color(Fields.text(frame, "color"));
        int wanted = permissions(Fields.number(frame, "permissions").orElseThrow(() -> new Refusal("Permissões inválidas.")));
        return manage(session, frame, (actor, space) -> {
            // The new role goes to the bottom, which still has to be below the person creating it.
            if (actor.rank() == 0) {
                throw new Refusal("Você precisa ter um cargo para criar outros abaixo dele.");
            }
            if (space.getRoles().size() >= MAX_ROLES) {
                throw new Refusal("Este servidor já tem 20 cargos.");
            }
            requireHeld(actor, wanted);
            List<Space.Role> roles = new ArrayList<>(space.getRoles().size() + 1);
            Space.Role role = new Space.Role("r_" + Ids.randomHex(4), name, color, wanted, 1);
            roles.add(role);
            space.getRoles().forEach(r -> roles.add(r.at(r.position() + 1)));
            space.setRoles(roles);
            AuditLog.record(session.id, "role.create", role.id(), name, space.getId());
        }, false);
    }

    private static JsonObject update(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String id = Fields.text(frame, "role");
        Optional<String> name = Fields.optionalText(frame, "name").map(raw -> SpaceService.title(raw, MAX_NAME, BAD_NAME));
        Optional<String> color = Fields.optionalText(frame, "color").map(RoleService::color);
        OptionalLong wanted = Fields.number(frame, "permissions");
        return manage(session, frame, (actor, space) -> {
            Space.Role old = below(actor, space, id);
            int permissions = wanted.isPresent() ? permissions(wanted.getAsLong()) : old.permissions();
            requireHeld(actor, permissions ^ old.permissions());
            Space.Role changed = new Space.Role(id, name.orElse(old.name()), color.orElse(old.color()), permissions, old.position());
            space.setRoles(space.getRoles().stream().map(r -> r.id().equals(id) ? changed : r).toList());
            AuditLog.record(session.id, "role.update", id, changed.name(), space.getId());
        }, false);
    }

    private static JsonObject delete(Session session, JsonObject frame) {
        String id = Fields.text(frame, "role");
        return manage(session, frame, (actor, space) -> {
            Space.Role old = below(actor, space, id);
            List<Space.Role> left = new ArrayList<>(space.getRoles().stream()
                    .sorted(Comparator.comparingInt(Space.Role::position)).toList());
            left.remove(old);
            for (int i = 0; i < left.size(); i++) {
                left.set(i, left.get(i).at(i + 1));
            }
            space.setRoles(left);
            List<SpaceMember> holders = SpaceViews.membersOf(space.getId()).stream().filter(m -> m.getRoles().contains(id)).toList();
            holders.forEach(member -> member.setRoles(member.getRoles().stream().filter(r -> !r.equals(id)).toList()));
            Saveable.saveAll(holders);
            AuditLog.record(session.id, "role.delete", id, old.name(), space.getId());
        }, true);
    }

    // The list arrives as the app shows it, highest first, with every role exactly once.
    private static JsonObject reorder(Session session, JsonObject frame) {
        List<String> order = Fields.strings(frame, "roles", MAX_ROLES);
        return manage(session, frame, (actor, space) -> {
            if (order.size() != space.getRoles().size() || order.stream().anyMatch(id -> space.role(id) == null)) {
                throw new Refusal("Envie a lista com todos os cargos, do mais alto ao mais baixo.");
            }
            List<Space.Role> roles = new ArrayList<>(order.size());
            for (int i = 0; i < order.size(); i++) {
                Space.Role role = space.role(order.get(i));
                int height = order.size() - i;
                if (height != role.position() && role.position() >= actor.rank()) {
                    throw new Refusal(ROLE_ABOVE);
                }
                roles.add(role.at(height));
            }
            space.setRoles(roles);
            AuditLog.record(session.id, "role.reorder", space.getId(), "", space.getId());
        }, false);
    }

    private static JsonObject assign(Session session, JsonObject frame) {
        String spaceId = Fields.text(frame, "space");
        String person = Fields.text(frame, "person");
        if (!Fields.has(frame, "roles") || !frame.get("roles").isJsonArray()) {
            throw new Refusal("Envie a lista de cargos.");
        }
        List<String> wanted = Fields.strings(frame, "roles", MAX_ROLES);
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, spaceId, Permissions.MANAGE_ROLES);
            Membership target = SpaceAccess.target(actor, person);
            if (!person.equals(session.id) && !actor.outranks(target)) {
                throw new Refusal(SpaceAccess.OUTRANKED);
            }
            Set<String> held = new HashSet<>(target.member().getRoles());
            for (String id : wanted) {
                if (!held.remove(id)) {
                    requireHeld(actor, below(actor, actor.space(), id).permissions());
                }
            }
            // What is left in the set is being taken away.
            for (String id : held) {
                if (actor.space().role(id) != null) {
                    below(actor, actor.space(), id);
                }
            }
            target.member().setRoles(wanted);
            target.member().save();
            String names = String.join(", ", wanted.stream().map(id -> actor.space().role(id).name()).toList());
            AuditLog.record(session.id, "member.roles", person, names, spaceId);
        });
        SpaceSync.memberChanged(spaceId, person);
        return answer(session, spaceId);
    }

    private static Space.Role below(Membership actor, Space space, String id) {
        Space.Role role = space.role(id);
        if (role == null) {
            throw new Refusal(UNKNOWN);
        }
        if (role.position() >= actor.rank()) {
            throw new Refusal(ROLE_ABOVE);
        }
        return role;
    }

    private static JsonObject manage(Session session, JsonObject frame, Change change, boolean membersToo) {
        String spaceId = Fields.text(frame, "space");
        Saveable.transaction(() -> {
            Membership actor = SpaceAccess.require(session.id, spaceId, Permissions.MANAGE_ROLES);
            change.apply(actor, actor.space());
            actor.space().save();
        });
        SpaceSync.changed(spaceId, membersToo);
        return answer(session, spaceId);
    }

    private static JsonObject answer(Session session, String spaceId) {
        JsonObject answer = new JsonObject();
        answer.add("space", SpaceViews.of(SpaceAccess.require(session.id, spaceId)));
        return answer;
    }

    private static String color(String raw) {
        String color = TextRules.color(raw);
        if (color == null) {
            throw new Refusal(BAD_COLOR);
        }
        return color;
    }

    @FunctionalInterface
    private interface Change {
        void apply(Membership actor, Space space);
    }
}
