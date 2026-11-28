package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.console.Console;
import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Attachment;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.entities.StoredMessage.AttachmentRef;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.MediaInfo;
import br.com.angatusistemas.voicerelay.utils.MediaInfo.Media;
import br.com.angatusistemas.voicerelay.utils.Uploads;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Files people attach to messages, kept on disk beside the database and outside the message storage count. Uploads are
 * streamed straight to disk, never held in memory. An upload no message takes within an hour is deleted, and past the
 * attachment ceiling the oldest files go and their messages show them as expired. Forwarded copies are other names of
 * the same bytes, which count once however many names they have.
 *
 * @author Angatu Sistemas
 */
public final class AttachmentStore {

    public static final long MAX_FILE_BYTES = 25L * 1024 * 1024;
    public static final long DEFAULT_LIMIT_BYTES = 10L * 1024 * 1024 * 1024;

    private static final String TABLE = Saveable.tableName(Attachment.class);
    // The bytes a row names: its own, or those of the upload it was forwarded from.
    private static final String CONTENT = "COALESCE(json_extract(data,'$.content'),id)";
    private static final long UNBOUND_TTL_MS = 3_600_000;
    private static final int MAX_PENDING_PER_PERSON = 20;
    private static final int MAX_NAME = 200;
    private static final int TARGET_PERCENT = 90;
    private static final int BATCH = 100;
    private static final AtomicLong BYTES = new AtomicLong();
    private static final AtomicBoolean ENFORCING = new AtomicBoolean();
    // Uploads on their way, by person, so many sent at once cannot all pass the same count of files waiting.
    private static final Map<String, Integer> RECEIVING = new ConcurrentHashMap<>();

    private AttachmentStore() {
    }

    public static void start() {
        Saveable.createIndex(Attachment.class, "owner");
        Saveable.createIndex(Attachment.class, "message");
        Saveable.createIndex(Attachment.class, "createdAt");
        Saveable.query(Attachment.class, "CREATE INDEX IF NOT EXISTS " + TABLE + "_content ON " + TABLE + "(" + CONTENT + ")");
        try {
            Files.createDirectories(dir());
            try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(dir(), "*.part")) {
                for (Path part : leftovers) {
                    Files.deleteIfExists(part);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot prepare the attachment folder " + dir(), e);
        }
        BYTES.set(measure());
    }

    /* Beside the database, which in the container lives on the /data volume; tests point it somewhere of their own. */
    public static Path dir() {
        String configured = System.getProperty("angatu.attachments");
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured);
        }
        Path db = Path.of(Saveable.databasePath()).toAbsolutePath();
        return db.getParent().resolve("attachments");
    }

    public static Path path(String id) {
        return dir().resolve(id);
    }

    public static Attachment upload(Session owner, String rawName, String declaredType, InputStream body) {
        AdminService.requireNotMuted(owner.id);
        int receiving = RECEIVING.merge(owner.id, 1, Integer::sum);
        try {
            if (pending(owner.id) + receiving > MAX_PENDING_PER_PERSON) {
                throw new Refusal(429, "Há anexos demais esperando envio. Envie a mensagem ou espere alguns minutos.");
            }
            return receive(owner, rawName, declaredType, body);
        } finally {
            RECEIVING.computeIfPresent(owner.id, (person, count) -> count <= 1 ? null : count - 1);
        }
    }

    private static Attachment receive(Session owner, String rawName, String declaredType, InputStream body) {
        long max = Settings.maxUploadBytes();
        String id = Ids.randomHex(16);
        Path part = dir().resolve(id + ".part");
        boolean kept = false;
        try {
            Uploads.Received received = Uploads.receive(body, part, max);
            long size = received.size();
            if (received.tooLarge()) {
                throw new Refusal(413, tooLarge(max));
            }
            if (size == 0) {
                throw new Refusal("O arquivo está vazio.");
            }
            Media media = MediaInfo.sniff(received.head(), received.headLength(), declaredType);
            if (media.refusal() != null) {
                throw new Refusal(415, media.refusal());
            }
            Files.move(part, path(id), StandardCopyOption.ATOMIC_MOVE);
            Attachment attachment = new Attachment();
            attachment.setId(id);
            attachment.setOwner(owner.id);
            attachment.setName(name(rawName));
            attachment.setType(media.type());
            attachment.setSize(size);
            attachment.setWidth(media.width());
            attachment.setHeight(media.height());
            attachment.setCreatedAt(System.currentTimeMillis());
            attachment.save();
            kept = true;
            added(size);
            return attachment;
        } catch (IOException e) {
            throw new Refusal("O envio do arquivo foi interrompido. Tente de novo.");
        } finally {
            if (!kept) {
                discard(part);
                discard(path(id));
            }
        }
    }

    public static String tooLarge(long max) {
        return "O arquivo passa de " + Uploads.readableSize(max) + ".";
    }

    static void added(long bytes) {
        if (BYTES.addAndGet(bytes) > limit()) {
            Thread.startVirtualThread(AttachmentStore::enforceLimit);
        }
    }

    /* New rows for files that already exist, for a forwarded message: the same bytes under another name, so deleting one
       never takes the other away, and counted only once. Not saved yet; the caller binds them to the message. */
    static List<Attachment> copy(List<AttachmentRef> refs, String owner) {
        List<Attachment> copies = new ArrayList<>(refs.size());
        boolean done = false;
        try {
            for (AttachmentRef ref : refs) {
                Attachment original = find(ref.id());
                if (original == null || !Files.exists(path(ref.id()))) {
                    continue;
                }
                Attachment copy = new Attachment();
                copy.setId(Ids.randomHex(16));
                copy.setOwner(owner);
                // The name the message shows, which a replaced text file keeps from the one it took the place of.
                copy.setName(ref.name());
                copy.setType(original.getType());
                copy.setSize(original.getSize());
                copy.setWidth(original.getWidth());
                copy.setHeight(original.getHeight());
                copy.setCreatedAt(System.currentTimeMillis());
                copy.setContent(link(path(ref.id()), path(copy.getId())) ? contentOf(original) : null);
                copies.add(copy);
            }
            done = true;
            return copies;
        } catch (IOException e) {
            Console.error("Could not copy an attachment: " + e.getMessage());
            throw new Refusal("Não foi possível copiar os anexos. Tente de novo.");
        } finally {
            if (!done) {
                discardCopies(copies);
            }
        }
    }

    // A second name for the same bytes costs no space; where the file system cannot, the bytes are copied. True for a name.
    private static boolean link(Path from, Path to) throws IOException {
        try {
            Files.createLink(to, from);
            return true;
        } catch (UnsupportedOperationException | FileSystemException e) {
            Files.copy(from, to);
            return false;
        }
    }

    private static String contentOf(Attachment attachment) {
        return attachment.getContent() == null ? attachment.getId() : attachment.getContent();
    }

    static void discardCopies(List<Attachment> copies) {
        copies.forEach(copy -> discard(path(copy.getId())));
    }

    private static String name(String raw) {
        String name = raw == null ? "" : raw.replaceAll("[\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069/\\\\]", "_").strip();
        if (name.isEmpty()) {
            return "arquivo";
        }
        return name.length() > MAX_NAME ? name.substring(name.length() - MAX_NAME) : name;
    }

    private static long pending(String owner) {
        return Saveable.query(Count.class, "SELECT json_object('n',COUNT(*)) AS data FROM " + TABLE
                + " WHERE json_extract(data,'$.owner')=? AND json_extract(data,'$.message') IS NULL", owner).getFirst().n();
    }

    /* Inside the send transaction: only the uploader's own files that no message has taken yet. */
    static List<AttachmentRef> claim(List<String> ids, String owner) {
        Map<String, Attachment> found = new HashMap<>();
        for (Attachment attachment : rows(ids)) {
            found.put(attachment.getId(), attachment);
        }
        List<AttachmentRef> refs = new ArrayList<>(ids.size());
        for (String id : ids) {
            Attachment attachment = found.get(id);
            if (attachment == null || !owner.equals(attachment.getOwner()) || attachment.getMessage() != null) {
                throw new Refusal("Um dos anexos não está mais disponível. Envie o arquivo de novo.");
            }
            refs.add(ref(attachment));
        }
        return refs;
    }

    static void bind(List<String> ids, String messageId, String chat) {
        if (ids.isEmpty()) {
            return;
        }
        List<Attachment> rows = rows(ids);
        for (Attachment attachment : rows) {
            attachment.setMessage(messageId);
            attachment.setChat(chat);
        }
        Saveable.saveAll(rows);
    }

    private static List<Attachment> rows(Collection<String> ids) {
        List<String> valid = ids.stream().filter(id -> Ids.matches(Ids.FILE, id)).toList();
        if (valid.isEmpty()) {
            return List.of();
        }
        return Saveable.query(Attachment.class, "SELECT data FROM " + TABLE + " WHERE id IN (" + MessageStore.placeholders(valid.size()) + ")",
                valid.toArray());
    }

    public static AttachmentRef ref(Attachment a) {
        return new AttachmentRef(a.getId(), a.getName(), a.getType(), a.getSize(), a.getWidth(), a.getHeight(), false);
    }

    public static Attachment find(String id) {
        return Ids.matches(Ids.FILE, id) ? Saveable.findById(Attachment.class, id) : null;
    }

    /* Forgets the rows and says how many bytes no remaining row names. The files and the running total follow only once
       the transaction around this is committed, through deleteFiles. */
    static long deleteRows(Collection<String> ids) {
        List<String> valid = ids.stream().filter(id -> Ids.matches(Ids.FILE, id)).toList();
        if (valid.isEmpty()) {
            return 0;
        }
        return Saveable.computeInTransaction(() -> {
            Map<String, Long> sizes = new HashMap<>();
            rows(valid).forEach(attachment -> sizes.put(contentOf(attachment), attachment.getSize()));
            Saveable.query(Attachment.class, "DELETE FROM " + TABLE + " WHERE id IN (" + MessageStore.placeholders(valid.size()) + ")",
                    valid.toArray());
            if (!sizes.isEmpty()) {
                Saveable.query(ContentRow.class, "SELECT json_object('content',c) AS data FROM (SELECT DISTINCT " + CONTENT + " AS c FROM "
                        + TABLE + " WHERE " + CONTENT + " IN (" + MessageStore.placeholders(sizes.size()) + "))", sizes.keySet().toArray())
                        .forEach(kept -> sizes.remove(kept.content()));
            }
            return sizes.values().stream().mapToLong(Long::longValue).sum();
        });
    }

    static void deleteFiles(Collection<String> ids, long freed) {
        BYTES.addAndGet(-freed);
        ids.stream().filter(id -> Ids.matches(Ids.FILE, id)).forEach(id -> discard(path(id)));
    }

    private static void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            Console.error("Could not delete attachment file " + file.getFileName() + ": " + e.getMessage());
        }
    }

    /* Read and deleted one at a time inside a transaction, so a message taking the file at that moment wins the race. */
    static int sweepUnbound() {
        long cutoff = System.currentTimeMillis() - UNBOUND_TTL_MS;
        List<Attachment> stale = Saveable.query(Attachment.class, "SELECT data FROM " + TABLE + " WHERE json_extract(data,'$.message') IS NULL "
                + "AND json_extract(data,'$.createdAt')<? LIMIT 500", cutoff);
        int removed = 0;
        for (Attachment attachment : stale) {
            List<String> id = List.of(attachment.getId());
            long freed = Saveable.computeInTransaction(() -> {
                Attachment current = Saveable.findById(Attachment.class, attachment.getId());
                return current != null && current.getMessage() == null ? deleteRows(id) : -1L;
            });
            if (freed >= 0) {
                deleteFiles(id, freed);
                removed++;
            }
        }
        if (removed > 0) {
            Console.log("Removed %d attachments no message took within an hour", removed);
        }
        return removed;
    }

    /* Past the ceiling the oldest files go first, under every name they have, until the total is back at the target; their
       messages keep a marker. */
    static boolean enforceLimit() {
        if (!ENFORCING.compareAndSet(false, true)) {
            return false;
        }
        try {
            long limit = limit();
            long total = measure();
            BYTES.set(total);
            if (total <= limit) {
                return false;
            }
            long before = total;
            long target = limit * TARGET_PERCENT / 100;
            int removed = 0;
            while (total > target) {
                List<Attachment> batch = Saveable.query(Attachment.class, "SELECT data FROM " + TABLE
                        + " ORDER BY json_extract(data,'$.createdAt') ASC LIMIT ?", BATCH);
                if (batch.isEmpty()) {
                    break;
                }
                for (Attachment oldest : batch) {
                    if (total <= target) {
                        break;
                    }
                    Eviction eviction = evict(contentOf(oldest));
                    total -= eviction.freed();
                    removed += eviction.names().size();
                }
            }
            BYTES.set(measure());
            Console.log("Attachment purge: %d -> %d bytes (limit %d), removed %d files", before, BYTES.get(), limit, removed);
            return true;
        } finally {
            ENFORCING.set(false);
        }
    }

    // Read inside the transaction, so a message that took one of the names a moment ago is told as well.
    private static Eviction evict(String content) {
        Eviction eviction = Saveable.computeInTransaction(() -> {
            List<Attachment> names = Saveable.query(Attachment.class, "SELECT data FROM " + TABLE + " WHERE " + CONTENT + "=?", content);
            return new Eviction(names, deleteRows(names.stream().map(Attachment::getId).toList()));
        });
        deleteFiles(eviction.names().stream().map(Attachment::getId).toList(), eviction.freed());
        eviction.names().stream().filter(name -> name.getMessage() != null).forEach(name -> expire(name.getMessage(), name.getId()));
        return eviction;
    }

    private static void expire(String messageId, String attachmentId) {
        StoredMessage updated = MessageStore.update(messageId, stored -> stored.setAttachments(stored.getAttachments().stream()
                .map(ref -> ref.id().equals(attachmentId) ? ref.asExpired() : ref).toList()));
        if (updated != null) {
            ChatService.broadcastUpdate(updated);
        }
    }

    // What the files take on disk: names of the same bytes are added up once.
    public static long measure() {
        return Saveable.query(Count.class, "SELECT json_object('n',COALESCE(SUM(size),0)) AS data FROM (SELECT MAX(json_extract(data,"
                + "'$.size')) AS size FROM " + TABLE + " GROUP BY " + CONTENT + ")").getFirst().n();
    }

    public static long bytes() {
        return BYTES.get();
    }

    public static long limit() {
        return Settings.attachmentLimit();
    }

    private record Count(long n) {
    }

    private record ContentRow(String content) {
    }

    private record Eviction(List<Attachment> names, long freed) {
    }
}
