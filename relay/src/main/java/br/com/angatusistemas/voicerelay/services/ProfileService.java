package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Profile;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Profiles: what each person shows about themselves and whether they appear online. Someone invisible is told apart from
 * someone offline by nobody: not by the status, and not by the time they were last seen.
 *
 * @author Angatu Sistemas
 */
public final class ProfileService {

    private static final int MAX_BIO = 190;
    private static final int MAX_STATUS_TEXT = 128;
    private static final int MAX_MANY = 100;
    private static final Set<String> STATUSES = Set.of(Profile.ONLINE, "idle", "dnd", Profile.INVISIBLE);
    private static final String TABLE = Saveable.tableName(Profile.class);

    private ProfileService() {
    }

    public static void start() {
        Saveable.createIndex(Profile.class, "lastSeen");
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "profile.set" -> set(session, frame);
            case "profile.get" -> get(session, frame);
            case "profile.many" -> many(session, frame);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    // For a connection being accepted: the profile is created the first time.
    static void arrive(String person, String name) {
        Saveable.transaction(() -> {
            long now = System.currentTimeMillis();
            Profile profile = Saveable.findById(Profile.class, person);
            if (profile == null) {
                profile = new Profile();
                profile.setId(person);
                profile.setBio("");
                profile.setStatusText("");
                profile.setStatus(Profile.ONLINE);
                profile.setAccent("");
                profile.setAvatar("");
                profile.setBanner("");
                profile.setFirstSeen(now);
                profile.setLastSeen(now);
            }
            setName(profile, name, now);
            if (!profile.hidden()) {
                profile.setLastSeen(now);
            }
            profile.save();
        });
    }

    static void rename(String person, String name) {
        Saveable.mutate(Profile.class, person, profile -> setName(profile, name, System.currentTimeMillis()));
    }

    // The moment a visible person goes away is the last time they were seen.
    static void depart(String person) {
        Saveable.mutate(Profile.class, person, profile -> {
            if (!profile.hidden()) {
                profile.setLastSeen(System.currentTimeMillis());
            }
        });
    }

    private static void setName(Profile profile, String name, long now) {
        if (!name.equals(profile.getName())) {
            profile.setName(name);
            profile.setSearchName(TextRules.fold(name));
            profile.setUpdatedAt(now);
        }
    }

    static Session.Look look(Profile profile) {
        return new Session.Look(profile.getStatus(), profile.getStatusText(), profile.getAccent(), profile.getAvatar(), profile.getBanner(),
                profile.getUpdatedAt());
    }

    static Map<String, Profile> many(Collection<String> people) {
        List<String> ids = people.stream().filter(Objects::nonNull).distinct().toList();
        Map<String, Profile> found = new HashMap<>();
        if (!ids.isEmpty()) {
            Saveable.query(Profile.class, "SELECT data FROM " + TABLE + " WHERE id IN (" + MessageStore.placeholders(ids.size()) + ")",
                    ids.toArray()).forEach(profile -> found.put(profile.getId(), profile));
        }
        return found;
    }

    static String nameIn(Map<String, Profile> profiles, String person) {
        Profile profile = profiles.get(person);
        return profile == null ? "Sem nome" : profile.getName();
    }

    static String nameOf(String person) {
        Profile profile = Saveable.findById(Profile.class, person);
        return profile == null ? "Sem nome" : profile.getName();
    }

    // What the person sees of their own profile, or what everyone else sees: "offline" stands for gone and for hidden.
    static JsonObject view(Profile profile, boolean own) {
        JsonObject view = new JsonObject();
        view.addProperty("id", profile.getId());
        view.addProperty("name", profile.getName());
        view.addProperty("bio", profile.getBio());
        view.addProperty("statusText", profile.getStatusText());
        boolean shown = own || !profile.hidden() && NetHub.visible(profile.getId());
        // The owner sees what they chose; the others see "idle" while every computer of theirs is unused.
        String status = own ? profile.getStatus() : NetHub.shownStatus(profile.getId(), profile.getStatus());
        view.addProperty("status", shown ? status : Profile.OFFLINE);
        view.addProperty("accent", profile.getAccent());
        view.addProperty("avatar", profile.getAvatar());
        view.addProperty("banner", profile.getBanner());
        view.addProperty("updatedAt", profile.getUpdatedAt());
        view.addProperty("lastSeen", profile.getLastSeen());
        view.addProperty("firstSeen", profile.getFirstSeen());
        return view;
    }

    private static JsonObject set(Session session, JsonObject frame) {
        Optional<String> bio = Fields.optionalText(frame, "bio").map(TextRules::clean);
        Optional<String> statusText = Fields.optionalText(frame, "statusText").map(TextRules::line);
        Optional<String> status = Fields.optionalText(frame, "status");
        Optional<String> accent = Fields.optionalText(frame, "accent");
        Optional<String> avatar = Fields.optionalText(frame, "avatar");
        Optional<String> banner = Fields.optionalText(frame, "banner");
        // Choosing a status or a colour is not speaking; text and pictures are.
        if (bio.isPresent() || statusText.isPresent() || avatar.isPresent() || banner.isPresent()) {
            AdminService.requireNotMuted(session.id);
        }
        if (bio.filter(text -> text.length() > MAX_BIO).isPresent()) {
            throw new Refusal("O texto sobre você pode ter até 190 caracteres.");
        }
        if (statusText.filter(text -> text.length() > MAX_STATUS_TEXT).isPresent()) {
            throw new Refusal("A frase de status pode ter até 128 caracteres.");
        }
        if (status.filter(value -> !STATUSES.contains(value)).isPresent()) {
            throw new Refusal("Status inválido.");
        }
        Optional<String> color = accent.map(value -> value.isEmpty() ? "" : TextRules.color(value));
        if (accent.isPresent() && color.isEmpty()) {
            throw new Refusal("Escolha uma cor no formato #rrggbb.");
        }
        List<String> released = Saveable.computeInTransaction(() -> {
            Profile profile = Saveable.findById(Profile.class, session.id);
            long now = System.currentTimeMillis();
            List<String> files = new ArrayList<>();
            Session.Look before = look(profile);
            String bioBefore = profile.getBio();
            if (avatar.isPresent()) {
                files.addAll(MediaStore.swap(profile.getAvatar(), avatar.get(), session.id, MediaStore.AVATAR));
                profile.setAvatar(avatar.get());
            }
            if (banner.isPresent()) {
                files.addAll(MediaStore.swap(profile.getBanner(), banner.get(), session.id, MediaStore.BANNER));
                profile.setBanner(banner.get());
            }
            bio.ifPresent(profile::setBio);
            statusText.ifPresent(profile::setStatusText);
            color.ifPresent(profile::setAccent);
            boolean wasHidden = profile.hidden();
            status.ifPresent(profile::setStatus);
            if (wasHidden != profile.hidden()) {
                profile.setLastSeen(now);
            }
            Session.Look after = look(profile);
            // Only what others read counts as an update: choosing a status leaves the time alone.
            boolean edited = !Objects.equals(bioBefore, profile.getBio()) || !before.statusText().equals(after.statusText())
                    || !before.accent().equals(after.accent()) || !before.avatar().equals(after.avatar())
                    || !before.banner().equals(after.banner());
            if (edited) {
                profile.setUpdatedAt(now);
            }
            profile.save();
            return files;
        });
        MediaStore.deleteFiles(released);
        NetHub.publishProfile(session.id);
        JsonObject answer = new JsonObject();
        answer.add("profile", view(Saveable.findById(Profile.class, session.id), true));
        return answer;
    }

    private static JsonObject get(Session session, JsonObject frame) {
        String id = Fields.text(frame, "id");
        Profile profile = Ids.matches(Ids.PERSON, id) ? Saveable.findById(Profile.class, id) : null;
        if (profile == null) {
            throw new Refusal("Perfil não encontrado.");
        }
        JsonObject answer = new JsonObject();
        answer.add("profile", view(profile, id.equals(session.id)));
        return answer;
    }

    private static JsonObject many(Session session, JsonObject frame) {
        List<String> ids = Fields.strings(frame, "ids", MAX_MANY);
        if (ids.size() > MAX_MANY) {
            throw new Refusal("Peça no máximo 100 perfis de cada vez.");
        }
        Map<String, Profile> found = many(ids.stream().filter(id -> Ids.matches(Ids.PERSON, id)).toList());
        JsonArray profiles = new JsonArray();
        ids.stream().map(found::get).filter(Objects::nonNull)
                .forEach(profile -> profiles.add(view(profile, profile.getId().equals(session.id))));
        JsonObject answer = new JsonObject();
        answer.add("profiles", profiles);
        return answer;
    }
}
