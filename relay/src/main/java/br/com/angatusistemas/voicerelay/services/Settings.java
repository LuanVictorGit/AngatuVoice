package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.ServerSettings;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

/**
 * The server-wide settings an administrator may change. Whatever was never set follows the environment, and without that
 * the built-in value, which is how the server behaved before these settings existed.
 *
 * @author Angatu Sistemas
 */
public final class Settings {

    private static final String ROW = "server";
    private static final String ANYONE = "anyone";
    private static final String ADMINS = "admins";
    private static final int MAX_MOTD = 500;
    private static final int DEFAULT_SENDS = 10;
    private static final int MAX_SENDS = 60;
    private static final long MIB = 1024 * 1024;
    private static final long MIN_ATTACHMENT_LIMIT = 100 * MIB;
    private static final long MIN_MEDIA_LIMIT = 50 * MIB;
    private static final long MAX_LIMIT = MIB * MIB;

    private Settings() {
    }

    private static ServerSettings stored() {
        ServerSettings stored = Saveable.findById(ServerSettings.class, ROW);
        if (stored == null) {
            stored = new ServerSettings();
            stored.setId(ROW);
        }
        return stored;
    }

    public static long maxUploadBytes() {
        Long value = stored().getMaxUploadBytes();
        return value == null ? AttachmentStore.MAX_FILE_BYTES : value;
    }

    public static long attachmentLimit() {
        Long value = stored().getAttachmentLimitBytes();
        return value != null ? value
                : fromEnvironment("angatu.attachment.limit", "ATTACHMENT_STORAGE_LIMIT_BYTES", AttachmentStore.DEFAULT_LIMIT_BYTES);
    }

    public static long mediaLimit() {
        Long value = stored().getMediaLimitBytes();
        return value != null ? value
                : fromEnvironment("angatu.media.limit", "MEDIA_STORAGE_LIMIT_BYTES", MediaStore.DEFAULT_LIMIT_BYTES);
    }

    static int sendsPerTenSeconds() {
        Integer value = stored().getSendsPerTenSeconds();
        return value == null ? DEFAULT_SENDS : value;
    }

    static boolean onlyAdminsCreateSpaces() {
        return ADMINS.equals(stored().getSpaceCreation());
    }

    // What every app learns about the server.
    static JsonObject publicView() {
        ServerSettings stored = stored();
        JsonObject view = new JsonObject();
        view.addProperty("motd", stored.getMotd() == null ? "" : stored.getMotd());
        view.addProperty("spaceCreation", ADMINS.equals(stored.getSpaceCreation()) ? ADMINS : ANYONE);
        view.addProperty("maxUploadBytes", maxUploadBytes());
        return view;
    }

    static JsonObject fullView() {
        JsonObject view = publicView();
        view.addProperty("attachmentLimitBytes", attachmentLimit());
        view.addProperty("mediaLimitBytes", mediaLimit());
        view.addProperty("sendsPerTenSeconds", sendsPerTenSeconds());
        return view;
    }

    // All or nothing: one value out of range and no setting changes. Returns the names of those changed.
    static List<String> apply(JsonObject frame) {
        return Saveable.computeInTransaction(() -> {
            ServerSettings settings = stored();
            List<String> changed = new ArrayList<>();
            if (Fields.has(frame, "motd")) {
                String motd = Fields.optionalText(frame, "motd").map(TextRules::clean)
                        .filter(text -> text.length() <= MAX_MOTD)
                        .orElseThrow(() -> new Refusal("A mensagem do dia pode ter até 500 caracteres."));
                settings.setMotd(motd);
                changed.add("motd");
            }
            if (Fields.has(frame, "spaceCreation")) {
                String who = Fields.text(frame, "spaceCreation");
                if (!ANYONE.equals(who) && !ADMINS.equals(who)) {
                    throw new Refusal("Escolha quem pode criar servidores: todos ou só administradores.");
                }
                settings.setSpaceCreation(who);
                changed.add("spaceCreation");
            }
            if (Fields.has(frame, "maxUploadBytes")) {
                settings.setMaxUploadBytes(within(frame, "maxUploadBytes", 1, AttachmentStore.MAX_FILE_BYTES,
                        "O tamanho máximo de anexo vai de 1 byte a 25 MB."));
                changed.add("maxUploadBytes");
            }
            if (Fields.has(frame, "attachmentLimitBytes")) {
                settings.setAttachmentLimitBytes(within(frame, "attachmentLimitBytes", MIN_ATTACHMENT_LIMIT, MAX_LIMIT,
                        "O espaço para anexos precisa ser de pelo menos 100 MB."));
                changed.add("attachmentLimitBytes");
            }
            if (Fields.has(frame, "mediaLimitBytes")) {
                settings.setMediaLimitBytes(within(frame, "mediaLimitBytes", MIN_MEDIA_LIMIT, MAX_LIMIT,
                        "O espaço para fotos e GIFs precisa ser de pelo menos 50 MB."));
                changed.add("mediaLimitBytes");
            }
            if (Fields.has(frame, "sendsPerTenSeconds")) {
                settings.setSendsPerTenSeconds((int) within(frame, "sendsPerTenSeconds", 1, MAX_SENDS,
                        "O limite de envio vai de 1 a 60 mensagens a cada 10 segundos."));
                changed.add("sendsPerTenSeconds");
            }
            if (changed.isEmpty()) {
                throw new Refusal("Nenhuma configuração para alterar.");
            }
            settings.save();
            return changed;
        });
    }

    private static long within(JsonObject frame, String key, long min, long max, String refusal) {
        OptionalLong value = Fields.number(frame, key);
        if (value.isEmpty() || value.getAsLong() < min || value.getAsLong() > max) {
            throw new Refusal(refusal);
        }
        return value.getAsLong();
    }

    /* A system property wins so tests can shrink limits; then the environment; anything unreadable keeps the default. */
    private static long fromEnvironment(String property, String env, long fallback) {
        String value = System.getProperty(property);
        if (value == null) {
            value = System.getenv(env);
        }
        if (value == null || !value.strip().matches("\\d{1,18}")) {
            return fallback;
        }
        return Math.max(1, Long.parseLong(value.strip()));
    }
}
