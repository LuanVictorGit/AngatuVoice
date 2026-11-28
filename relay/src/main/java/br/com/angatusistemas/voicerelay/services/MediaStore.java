package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Media;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.ProfileImage;
import br.com.angatusistemas.voicerelay.utils.SlidingWindow;
import br.com.angatusistemas.voicerelay.utils.Uploads;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Profile and space pictures on disk beside the database: WebP and GIF checked from their bytes, bounded in size, count
 * and total, and kept only while a profile or a space uses them.
 *
 * @author Angatu Sistemas
 */
public final class MediaStore {

    public static final String AVATAR = "avatar";
    public static final String BANNER = "banner";
    public static final String ICON = "icon";
    public static final long MAX_PICTURE_BYTES = 1024 * 1024;
    public static final long MAX_BANNER_BYTES = 3 * 1024 * 1024;
    public static final long DEFAULT_LIMIT_BYTES = 1024L * 1024 * 1024;

    private static final int PICTURE_SIDE = 512;
    private static final int BANNER_WIDTH = 1920;
    private static final int BANNER_HEIGHT = 1080;
    private static final long UNUSED_TTL_MS = 3_600_000;
    private static final int MAX_UNUSED_PER_PERSON = 10;
    private static final long WINDOW_MS = 600_000;
    private static final SlidingWindow BY_PERSON = new SlidingWindow(20, WINDOW_MS);
    // Identities cost nothing, so the address they come from is bounded as well.
    private static final SlidingWindow BY_ADDRESS = new SlidingWindow(60, WINDOW_MS);
    private static final String TABLE = Saveable.tableName(Media.class);
    private static final AtomicLong BYTES = new AtomicLong();

    private MediaStore() {
    }

    public static void start() {
        Saveable.createIndex(Media.class, "owner");
        Saveable.createIndex(Media.class, "used");
        Saveable.createIndex(Media.class, "createdAt");
        try {
            Files.createDirectories(dir());
            try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(dir(), "*.part")) {
                for (Path part : leftovers) {
                    Files.deleteIfExists(part);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare the media folder " + dir(), e);
        }
        BYTES.set(Saveable.query(Total.class, "SELECT json_object('n',COALESCE(SUM(json_extract(data,'$.size')),0)) AS data FROM " + TABLE)
                .getFirst().n());
    }

    public static Path dir() {
        String configured = System.getProperty("angatu.media");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        return Path.of(Saveable.databasePath()).toAbsolutePath().getParent().resolve("media");
    }

    public static Path path(String id) {
        return dir().resolve(id);
    }

    public static Media find(String id) {
        return Ids.matches(Ids.FILE, id) ? Saveable.findById(Media.class, id) : null;
    }

    public static long bytes() {
        return BYTES.get();
    }

    public static long maxBytes(String kind) {
        return BANNER.equals(kind) ? MAX_BANNER_BYTES : MAX_PICTURE_BYTES;
    }

    public static Media upload(Session owner, String kind, InputStream body, long declaredLength) {
        AdminService.requireNotMuted(owner.id);
        if (!AVATAR.equals(kind) && !BANNER.equals(kind) && !ICON.equals(kind)) {
            throw new Refusal("Tipo de imagem inválido.");
        }
        long max = maxBytes(kind);
        String tooLarge = "A imagem passa de " + Uploads.readableSize(max) + ".";
        if (declaredLength > max) {
            throw new Refusal(413, tooLarge);
        }
        if (!BY_PERSON.take(owner.id) || !BY_ADDRESS.take(owner.address)) {
            throw new Refusal(429, "Muitos envios de imagem em pouco tempo. Espere alguns minutos.");
        }
        requireRoom(Math.max(0, declaredLength));
        String id = Ids.randomHex(16);
        Path part = dir().resolve(id + ".part");
        boolean kept = false;
        try {
            Uploads.Received received = Uploads.receive(body, part, max);
            if (received.tooLarge()) {
                throw new Refusal(413, tooLarge);
            }
            ProfileImage.Image image = ProfileImage.inspect(part)
                    .orElseThrow(() -> new Refusal(415, "Use uma imagem WebP ou GIF válida."));
            boolean banner = BANNER.equals(kind);
            if (image.width() > (banner ? BANNER_WIDTH : PICTURE_SIDE) || image.height() > (banner ? BANNER_HEIGHT : PICTURE_SIDE)) {
                throw new Refusal(banner ? "A capa pode ter no máximo 1920 × 1080 pixels." : "A imagem pode ter no máximo 512 × 512 pixels.");
            }
            reserve(received.size());
            try {
                Files.move(part, path(id), StandardCopyOption.ATOMIC_MOVE);
                Media media = new Media();
                media.setId(id);
                media.setOwner(owner.id);
                media.setKind(kind);
                media.setType(image.type());
                media.setSize(received.size());
                media.setWidth(image.width());
                media.setHeight(image.height());
                media.setAnimated(image.animated());
                media.setCreatedAt(System.currentTimeMillis());
                media.save();
                kept = true;
                trimUnused(owner.id);
                return media;
            } finally {
                if (!kept) {
                    BYTES.addAndGet(-received.size());
                }
            }
        } catch (IOException e) {
            throw new Refusal("O envio da imagem foi interrompido. Tente de novo.");
        } finally {
            if (!kept) {
                discard(part);
                discard(path(id));
            }
        }
    }

    private static void requireRoom(long size) {
        if (BYTES.get() + size > Settings.mediaLimit()) {
            throw new Refusal(507, "O espaço de fotos e GIFs do servidor está cheio.");
        }
    }

    // Counted before the file is kept, so uploads arriving together cannot all slip under the ceiling.
    private static void reserve(long size) {
        long limit = Settings.mediaLimit();
        long current;
        do {
            current = BYTES.get();
            if (current + size > limit) {
                throw new Refusal(507, "O espaço de fotos e GIFs do servidor está cheio.");
            }
        } while (!BYTES.compareAndSet(current, current + size));
    }

    /* Inside the caller's transaction: puts a picture in the place of another. The new one must be the caller's, of the
       right kind and used nowhere else; the old one is removed. Returns the files to delete after the commit. */
    static List<String> swap(String old, String wanted, String owner, String kind) {
        if (wanted.equals(old == null ? "" : old)) {
            return List.of();
        }
        if (!wanted.isEmpty()) {
            Media media = find(wanted);
            if (media == null || !owner.equals(media.getOwner()) || !kind.equals(media.getKind()) || media.isUsed()) {
                throw new Refusal("Essa imagem não está disponível. Envie o arquivo de novo.");
            }
            media.setUsed(true);
            media.save();
        }
        return release(old);
    }

    // Inside the caller's transaction: forgets the rows and returns the files to delete after the commit.
    static List<String> release(String... ids) {
        List<String> released = new ArrayList<>(ids.length);
        for (String id : ids) {
            Media media = id == null ? null : find(id);
            if (media != null) {
                media.delete();
                released.add(id);
            }
        }
        return released;
    }

    static void deleteFiles(List<String> ids) {
        for (String id : ids) {
            if (!Ids.matches(Ids.FILE, id)) {
                continue;
            }
            try {
                Path file = path(id);
                long size = Files.exists(file) ? Files.size(file) : 0;
                if (Files.deleteIfExists(file)) {
                    BYTES.addAndGet(-size);
                }
            } catch (IOException e) {
                Console.error("Could not delete media file " + id + ": " + e.getMessage());
            }
        }
    }

    // Someone uploading again and again without using any keeps only the newest few.
    private static void trimUnused(String owner) {
        List<Media> extra = Saveable.query(Media.class, "SELECT data FROM " + TABLE + " WHERE json_extract(data,'$.owner')=? "
                + "AND json_extract(data,'$.used')=0 ORDER BY json_extract(data,'$.createdAt') DESC LIMIT -1 OFFSET ?",
                owner, MAX_UNUSED_PER_PERSON);
        removeUnused(extra);
    }

    public static int sweepUnused() {
        BY_PERSON.sweep();
        BY_ADDRESS.sweep();
        int removed = removeUnused(Saveable.query(Media.class, "SELECT data FROM " + TABLE + " WHERE json_extract(data,'$.used')=0 "
                + "AND json_extract(data,'$.createdAt')<? LIMIT 500", System.currentTimeMillis() - UNUSED_TTL_MS));
        if (removed > 0) {
            Console.log("Removed %d pictures nothing used within an hour", removed);
        }
        return removed;
    }

    /* Each one is read again inside a transaction, so a profile taking the picture at that moment wins the race. */
    private static int removeUnused(List<Media> candidates) {
        List<String> files = new ArrayList<>(candidates.size());
        for (Media candidate : candidates) {
            Saveable.transaction(() -> {
                Media current = Saveable.findById(Media.class, candidate.getId());
                if (current != null && !current.isUsed()) {
                    current.delete();
                    files.add(current.getId());
                }
            });
        }
        deleteFiles(files);
        return files.size();
    }

    private static void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            Console.error("Could not discard an unfinished upload " + file.getFileName() + ": " + e.getMessage());
        }
    }

    private record Total(long n) {
    }
}
