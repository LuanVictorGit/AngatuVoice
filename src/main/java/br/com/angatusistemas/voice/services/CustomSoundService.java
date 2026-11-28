package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voice.entities.CustomSound;
import br.com.angatusistemas.voice.utils.AppDirs;
import br.com.angatusistemas.voice.utils.AudioProbe;
import br.com.angatusistemas.voice.utils.SoundEvents;
import io.javalin.http.BadRequestResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The sounds the person brought for their notifications: checked to really be short audio before they are kept in the
 * data folder, at most thirty of them. A record and its file change together, inside the database's write turn.
 *
 * @author Angatu Sistemas
 */
public final class CustomSoundService {

    public static final int MAX_FILES = 30;
    private static final int MAX_NAME = 80;
    // An encoder pads the end of what it writes: a file cut at exactly the limit measures a little over it.
    private static final long DURATION_SLACK_MS = 500;

    private CustomSoundService() {
    }

    public static List<CustomSound> list() {
        return Saveable.findAll(CustomSound.class).stream()
                .filter(sound -> Files.isRegularFile(file(sound.getId())))
                .sorted(Comparator.comparingLong(CustomSound::getCreatedAt).thenComparing(CustomSound::getId))
                .toList();
    }

    public static Optional<Content> read(String id) {
        return find(id).flatMap(sound -> {
            try {
                return Optional.of(new Content(sound.getType(), Files.readAllBytes(file(id))));
            } catch (NoSuchFileException e) {
                // Deleted between the lookup and the read.
                return Optional.empty();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    public static Saved store(String id, String name, Kind kind, byte[] data) {
        CustomSound sound = describe(id, name, kind, data);
        Path partial = null;
        try {
            partial = Files.createTempFile(Files.createDirectories(folder()), "upload-", ".part");
            Files.write(partial, data);
            Path ready = partial;
            return new Saved(sound, Saveable.computeInTransaction(() -> publish(sound, ready)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            discard(partial);
        }
    }

    /* Returns the sound choices as they are stored after every event that used this file went back to the default. */
    public static Optional<String> remove(String id) {
        if (!SoundEvents.validId(id)) {
            return Optional.empty();
        }
        return Saveable.computeInTransaction(() -> {
            if (!Saveable.deleteById(CustomSound.class, id)) {
                return Optional.empty();
            }
            try {
                Files.deleteIfExists(file(id));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return Optional.of(SettingsService.forgetCustomSound(id));
        });
    }

    private static CustomSound describe(String id, String name, Kind kind, byte[] data) {
        if (!SoundEvents.validId(id)) {
            throw new BadRequestResponse("Identificador de som inválido.");
        }
        String clean = name.strip();
        if (clean.isEmpty() || clean.length() > MAX_NAME || clean.codePoints().anyMatch(Character::isISOControl)) {
            throw new BadRequestResponse("Dê ao som um nome de até " + MAX_NAME + " caracteres.");
        }
        if (data.length > kind.maxBytes()) {
            throw new BadRequestResponse(kind.tooBig());
        }
        AudioProbe.Audio audio = AudioProbe.inspect(data)
                .orElseThrow(() -> new BadRequestResponse("Esse arquivo não é um áudio WAV, MP3, OGG, FLAC ou M4A."));
        Long duration = audio.durationMs().isPresent() ? audio.durationMs().getAsLong() : null;
        if (duration != null && duration > kind.maxSeconds() * 1000L + DURATION_SLACK_MS) {
            throw new BadRequestResponse("O áudio passa de " + kind.maxSeconds() + " segundos.");
        }
        CustomSound sound = new CustomSound();
        sound.setId(id);
        sound.setName(clean);
        sound.setKind(kind.label());
        sound.setFormat(audio.format().name().toLowerCase(Locale.ROOT));
        sound.setType(audio.format().contentType());
        sound.setSize(data.length);
        sound.setDurationMs(duration);
        sound.setCreatedAt(System.currentTimeMillis());
        return sound;
    }

    /* Runs in the write turn, so two uploads cannot both take the last free place. Answers whether the sound is new. */
    private static boolean publish(CustomSound sound, Path ready) {
        boolean replacing = find(sound.getId()).isPresent();
        if (!replacing && list().size() >= MAX_FILES) {
            throw new BadRequestResponse("Você já guardou " + MAX_FILES + " sons. Apague um para adicionar outro.");
        }
        sound.save();
        try {
            Files.move(ready, file(sound.getId()), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return !replacing;
    }

    private static Optional<CustomSound> find(String id) {
        if (!SoundEvents.validId(id)) {
            return Optional.empty();
        }
        return Optional.ofNullable(Saveable.findById(CustomSound.class, id))
                .filter(_ -> Files.isRegularFile(file(id)));
    }

    private static void discard(Path partial) {
        if (partial == null) {
            return;
        }
        try {
            Files.deleteIfExists(partial);
        } catch (IOException e) {
            Console.warn("Could not remove a partial sound upload: %s", e.getMessage());
        }
    }

    private static Path folder() {
        return AppDirs.data().resolve("sounds");
    }

    // The prefix keeps an id such as "con" or "nul" from naming a Windows device.
    private static Path file(String id) {
        return folder().resolve("sound-" + id);
    }

    public enum Kind {

        ALERT(1, 10), RING(5, 60);

        private final int maxMegabytes;
        private final int maxSeconds;

        Kind(int maxMegabytes, int maxSeconds) {
            this.maxMegabytes = maxMegabytes;
            this.maxSeconds = maxSeconds;
        }

        /* The notification is the kind of a request that names none. */
        public static Optional<Kind> of(String label) {
            if (label == null) {
                return Optional.of(ALERT);
            }
            for (Kind kind : values()) {
                if (kind.label().equals(label)) {
                    return Optional.of(kind);
                }
            }
            return Optional.empty();
        }

        public String label() {
            return name().toLowerCase(Locale.ROOT);
        }

        public long maxBytes() {
            return maxMegabytes * 1024L * 1024;
        }

        public int maxSeconds() {
            return maxSeconds;
        }

        public String tooBig() {
            return "O arquivo passa de " + maxMegabytes + " MB.";
        }
    }

    public record Saved(CustomSound sound, boolean created) {
    }

    public record Content(String contentType, byte[] data) {
    }
}
