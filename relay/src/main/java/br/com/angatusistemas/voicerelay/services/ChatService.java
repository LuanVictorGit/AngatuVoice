package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.entities.StoredMessage.AttachmentRef;
import br.com.angatusistemas.voicerelay.entities.StoredMessage.Embed;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The chat as the server runs it: every message is checked against who may read and write the chat, stored, and spread to
 * every connection of every member. Apps only show what this confirmed. Legacy apps keep their old frames until they update.
 *
 * @author Angatu Sistemas
 */
public final class ChatService {

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern EMOJI = Pattern.compile("[^\\s\\p{Cntrl}<>]{1,32}");
    private static final int MAX_ATTACHMENTS = 10;
    private static final int MAX_REACTIONS = 20;
    private static final int MAX_PINS = 50;
    private static final int DEFAULT_PAGE = 50;
    private static final int MAX_PAGE = 100;
    private static final int UNREAD_CAP = 100;
    private static final int MENTION_WINDOW = 1000;
    private static final int REF_TEXT = 300;
    private static final int LAST_TEXT = 80;
    private static final int UNREAD_BATCH = 400;
    private static final long TYPING_EVERY_MS = 3_000;
    private static final int MAX_TYPING_CHATS = 64;
    static final String TOO_FAST = "Você está enviando mensagens rápido demais. Espere alguns segundos.";

    private ChatService() {
    }

    static JsonObject handle(Session session, String type, JsonObject frame) {
        return switch (type) {
            case "chat.send" -> send(session, frame);
            case "chat.edit" -> edit(session, frame);
            case "chat.delete" -> delete(session, frame);
            case "chat.react" -> react(session, frame);
            case "chat.pin" -> pin(session, frame);
            case "chat.replaceFile" -> replaceFile(session, frame);
            case "chat.forward" -> ForwardService.forward(session, frame);
            case "chat.search" -> SearchService.search(session, frame);
            case "chat.pins" -> pins(session, frame);
            case "chat.history" -> history(session, frame);
            case "chat.read" -> read(session, frame);
            case "chat.typing" -> typing(session, frame);
            case "chat.unread" -> unread(session);
            default -> throw new Refusal("Este pedido não existe.");
        };
    }

    /* The app names a private chat by the other person; the server always answers with the canonical pair. */
    static String canonical(Session session, String chat) {
        if (NetHub.PUBLIC_GROUP.equals(chat)) {
            return chat;
        }
        if (Ids.matches(Ids.GROUP, chat) || Ids.matches(Ids.CHANNEL, chat)) {
            if (!session.canRead(chat)) {
                throw new Refusal("Você não participa desta conversa.");
            }
            return chat;
        }
        if (chat.startsWith("dm:")) {
            String rest = chat.substring(3);
            if (Ids.matches(Ids.PERSON, rest)) {
                return direct(session.id, rest);
            }
            int plus = rest.indexOf('+');
            if (plus > 0 && Ids.matches(Ids.PERSON, rest.substring(0, plus)) && Ids.matches(Ids.PERSON, rest.substring(plus + 1))) {
                String pair = direct(rest.substring(0, plus), rest.substring(plus + 1));
                if (!session.canRead(pair)) {
                    throw new Refusal("Você não participa desta conversa.");
                }
                return pair;
            }
        }
        throw new Refusal("Conversa inválida.");
    }

    static String direct(String a, String b) {
        return "dm:" + (a.compareTo(b) <= 0 ? a + "+" + b : b + "+" + a);
    }

    private static String other(String chat, String person) {
        int plus = chat.indexOf('+');
        String a = chat.substring(3, plus);
        return a.equals(person) ? chat.substring(plus + 1) : a;
    }

    static String nonce(JsonObject frame) {
        String nonce = Fields.text(frame, "nonce");
        if (!NONCE.matcher(nonce).matches()) {
            throw new Refusal("Pedido inválido: falta o identificador da mensagem.");
        }
        return nonce;
    }

    // A message about to be stored, written by this person, with nothing but its text.
    static StoredMessage draft(Session session, String chat, String text, String nonce) {
        StoredMessage message = new StoredMessage();
        message.setChat(chat);
        message.setRecipient(chat.startsWith("dm:") ? other(chat, session.id) : null);
        message.setSender(session.id);
        message.setName(session.name);
        message.setTs(System.currentTimeMillis());
        message.setText(text);
        message.setNonce(nonce);
        return message;
    }

    private static JsonObject send(Session session, JsonObject frame) {
        if (!session.allowSend(1)) {
            throw new Refusal(TOO_FAST);
        }
        AdminService.requireNotMuted(session.id);
        String chat = canonical(session, Fields.text(frame, "chat"));
        String nonce = nonce(frame);
        StoredMessage repeated = MessageStore.findByNonce(session.id, nonce);
        if (repeated != null) {
            return messageAnswer(repeated);
        }
        String text = TextRules.clean(Fields.text(frame, "text"));
        if (text.length() > TextRules.MAX_TEXT) {
            throw new Refusal("A mensagem passa de 4.000 caracteres.");
        }
        List<String> attachments = Fields.strings(frame, "attachments", MAX_ATTACHMENTS);
        if (attachments.size() > MAX_ATTACHMENTS) {
            throw new Refusal("Envie no máximo 10 anexos por mensagem.");
        }
        if (text.isEmpty() && attachments.isEmpty()) {
            throw new Refusal("Escreva uma mensagem ou anexe um arquivo.");
        }
        String replyTo = Fields.text(frame, "replyTo");
        if (!replyTo.isEmpty()) {
            StoredMessage target = MessageStore.find(replyTo);
            if (target == null || !chat.equals(target.getChat())) {
                throw new Refusal("A mensagem que você respondeu não está mais disponível.");
            }
        }
        StoredMessage message = draft(session, chat, text, nonce);
        message.setReplyTo(replyTo.isEmpty() ? null : replyTo);
        List<String> mentions = TextRules.mentions(text);
        message.setMentions(mentions.isEmpty() ? null : mentions);
        boolean[] fresh = new boolean[1];
        StoredMessage stored = Saveable.computeInTransaction(() -> {
            // Checked with the write turn held, so someone just removed from a space writes nothing more in it.
            SpaceAccess.requireWrite(session, chat);
            StoredMessage again = MessageStore.findByNonce(session.id, nonce);
            if (again != null) {
                return again;
            }
            if (!attachments.isEmpty()) {
                message.setAttachments(AttachmentStore.claim(attachments, session.id));
            }
            MessageStore.insert(message);
            AttachmentStore.bind(attachments, message.getId(), chat);
            fresh[0] = true;
            return message;
        });
        if (fresh[0]) {
            publish(stored);
        }
        return messageAnswer(stored);
    }

    // A message just stored: spread to the conversation, marked delivered, and its links looked up.
    static void publish(StoredMessage message) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.new");
        event.add("message", view(message));
        NetHub.toChat(message.getChat(), event.toString(), null);
        if (message.getEmbeds().isEmpty()) {
            LinkPreview.schedule(message);
        }
        markDelivered(message.getChat(), message.getSeq(), message.getSender());
    }

    private static JsonObject edit(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        StoredMessage message = readable(session, Fields.text(frame, "id"));
        boolean own = session.id.equals(message.getSender());
        if (!own && !AdminService.powers(session.id)) {
            throw new Refusal("Só quem escreveu pode editar a mensagem.");
        }
        if (own) {
            SpaceAccess.requireWrite(session, message.getChat());
        }
        String text = TextRules.clean(Fields.text(frame, "text"));
        if (text.length() > TextRules.MAX_TEXT) {
            throw new Refusal("A mensagem passa de 4.000 caracteres.");
        }
        if (text.isEmpty() && message.getAttachments().isEmpty()) {
            throw new Refusal("A mensagem não pode ficar vazia.");
        }
        long now = Math.max(System.currentTimeMillis(), message.getEdited() + 1);
        List<String> mentions = TextRules.mentions(text);
        StoredMessage updated = MessageStore.update(message.getId(), stored -> {
            stored.setText(text);
            stored.setEdited(now);
            stored.setMentions(mentions.isEmpty() ? null : mentions);
            stored.setEmbeds(null);
        });
        if (updated == null) {
            throw new Refusal("Mensagem não encontrada.");
        }
        if (!own) {
            moderated(session, "chat.edit", updated);
        }
        broadcastUpdate(updated);
        LinkPreview.schedule(updated);
        return messageAnswer(updated);
    }

    /* A text file already sent (.md, .txt) gets new content without a new message: the author or an administrator in
       admin mode uploads the new version, which takes the old one's place; the old file is deleted. */
    private static JsonObject replaceFile(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        StoredMessage message = readable(session, Fields.text(frame, "id"));
        boolean own = session.id.equals(message.getSender());
        if (!own && !AdminService.powers(session.id)) {
            throw new Refusal("Só quem enviou pode editar o arquivo.");
        }
        String oldId = Fields.text(frame, "file");
        String newId = Fields.text(frame, "with");
        long[] freed = new long[1];
        // One transaction: the new file is taken, shown and bound and the old one forgotten, or nothing changes at all.
        StoredMessage updated = Saveable.computeInTransaction(() -> {
            if (own) {
                SpaceAccess.requireWrite(session, message.getChat());
            }
            StoredMessage current = MessageStore.find(message.getId());
            if (current == null) {
                throw new Refusal("Mensagem não encontrada.");
            }
            AttachmentRef old = current.getAttachments().stream().filter(a -> a.id().equals(oldId)).findFirst()
                    .orElseThrow(() -> new Refusal("Arquivo não encontrado nesta mensagem."));
            if (!isText(old.type(), old.name())) {
                throw new Refusal("Só arquivos de texto podem ser editados.");
            }
            AttachmentRef fresh = AttachmentStore.claim(List.of(newId), session.id).getFirst();
            if (!isText(fresh.type(), fresh.name())) {
                throw new Refusal("A nova versão precisa ser um arquivo de texto.");
            }
            long now = Math.max(System.currentTimeMillis(), current.getEdited() + 1);
            StoredMessage saved = MessageStore.update(current.getId(), stored -> {
                List<AttachmentRef> refs = new ArrayList<>(stored.getAttachments());
                refs.replaceAll(a -> a.id().equals(oldId)
                        ? new AttachmentRef(fresh.id(), old.name(), fresh.type(), fresh.size(), 0, 0, false) : a);
                stored.setAttachments(refs);
                stored.setEdited(now);
            });
            AttachmentStore.bind(List.of(newId), saved.getId(), saved.getChat());
            freed[0] = AttachmentStore.deleteRows(List.of(oldId));
            return saved;
        });
        AttachmentStore.deleteFiles(List.of(oldId), freed[0]);
        if (!own) {
            moderated(session, "chat.replaceFile", updated);
        }
        broadcastUpdate(updated);
        return messageAnswer(updated);
    }

    private static boolean isText(String type, String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return type.startsWith("text/") || lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt");
    }

    private static JsonObject delete(Session session, JsonObject frame) {
        StoredMessage message = readable(session, Fields.text(frame, "id"));
        boolean own = session.id.equals(message.getSender());
        if (!own && !AdminService.powers(session.id)) {
            if (!SpaceAccess.moderates(session, message.getChat())) {
                throw new Refusal("Você só pode apagar as suas mensagens.");
            }
            if (SpaceAccess.ownsSpaceOf(session, message.getChat(), message.getSender())) {
                throw new Refusal("Só o dono do servidor apaga as mensagens dele.");
            }
        }
        MessageStore.delete(message);
        if (!own) {
            moderated(session, "chat.delete", message);
        }
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.delete");
        event.addProperty("id", message.getId());
        event.addProperty("chat", message.getChat());
        NetHub.toChat(message.getChat(), event.toString(), null);
        return new JsonObject();
    }

    // Acting on someone else's message is moderation, recorded in the space it happened in.
    private static void moderated(Session session, String action, StoredMessage message) {
        AuditLog.record(session.id, action, message.getSender(), "Mensagem " + message.getId(),
                SpaceAccess.spaceOf(session, message.getChat()));
    }

    private static JsonObject react(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        String emoji = Fields.text(frame, "emoji");
        if (!EMOJI.matcher(emoji).matches() || emoji.chars().allMatch(c -> c < 0x80)) {
            throw new Refusal("Reação inválida.");
        }
        boolean on = Fields.flag(frame, "on");
        StoredMessage message = readable(session, Fields.text(frame, "id"));
        if (Ids.matches(Ids.CHANNEL, message.getChat())) {
            SpaceAccess.requireUnmuted(session, message.getChat());
        }
        boolean[] full = new boolean[1];
        StoredMessage updated = MessageStore.update(message.getId(), stored -> {
            Map<String, List<String>> reactions = new LinkedHashMap<>(stored.getReactions());
            List<String> users = new ArrayList<>(reactions.getOrDefault(emoji, List.of()));
            if (on && !users.contains(session.id)) {
                if (!reactions.containsKey(emoji) && reactions.size() >= MAX_REACTIONS) {
                    full[0] = true;
                    return;
                }
                users.add(session.id);
            } else if (!on) {
                users.remove(session.id);
            }
            if (users.isEmpty()) {
                reactions.remove(emoji);
            } else {
                reactions.put(emoji, users);
            }
            stored.setReactions(reactions.isEmpty() ? null : reactions);
        });
        if (updated == null) {
            throw new Refusal("Mensagem não encontrada.");
        }
        if (full[0]) {
            throw new Refusal("Esta mensagem já tem 20 reações diferentes.");
        }
        broadcastUpdate(updated);
        return messageAnswer(updated);
    }

    /* Anyone in a conversation pins or unpins, as in group chats people already use; in a space channel it takes the
       permission to moderate messages. Each conversation keeps up to 50. */
    private static JsonObject pin(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        boolean on = Fields.flag(frame, "on");
        StoredMessage message = readable(session, Fields.text(frame, "id"));
        boolean inChannel = Ids.matches(Ids.CHANNEL, message.getChat());
        if (inChannel && !AdminService.powers(session.id) && !SpaceAccess.moderates(session, message.getChat())) {
            throw new Refusal("Você não tem permissão para fixar mensagens neste canal.");
        }
        // Counted with the write turn held, so pins arriving together cannot all pass the same count.
        StoredMessage updated = Saveable.computeInTransaction(() -> {
            StoredMessage current = MessageStore.find(message.getId());
            if (on && current != null && current.getPinned() == 0
                    && MessageStore.pinned(current.getChat(), MAX_PINS).size() >= MAX_PINS) {
                throw new Refusal("Esta conversa já tem 50 mensagens fixadas. Desafixe alguma antes.");
            }
            return MessageStore.update(message.getId(), stored -> {
                if (on && stored.getPinned() == 0) {
                    stored.setPinned(System.currentTimeMillis());
                    stored.setPinnedBy(session.id);
                } else if (!on) {
                    stored.setPinned(0);
                    stored.setPinnedBy(null);
                }
            });
        });
        if (updated == null) {
            throw new Refusal("Mensagem não encontrada.");
        }
        if (inChannel) {
            moderated(session, on ? "chat.pin" : "chat.unpin", updated);
        }
        broadcastUpdate(updated);
        return messageAnswer(updated);
    }

    private static JsonObject pins(Session session, JsonObject frame) {
        String chat = canonical(session, Fields.text(frame, "chat"));
        JsonObject answer = new JsonObject();
        answer.addProperty("chat", chat);
        answer.add("messages", views(MessageStore.pinned(chat, MAX_PINS)));
        return answer;
    }

    private static JsonObject history(Session session, JsonObject frame) {
        String chat = canonical(session, Fields.text(frame, "chat"));
        int limit = (int) Math.clamp(Fields.number(frame, "limit", DEFAULT_PAGE), 1, MAX_PAGE);
        List<StoredMessage> page;
        if (frame.has("before")) {
            page = MessageStore.before(chat, Fields.number(frame, "before", Long.MAX_VALUE), limit);
        } else if (frame.has("after")) {
            page = MessageStore.after(chat, Fields.number(frame, "after", 0), limit);
        } else if (frame.has("around")) {
            page = MessageStore.around(chat, Fields.number(frame, "around", 0), limit);
        } else {
            page = MessageStore.latest(chat, limit);
        }
        JsonObject answer = new JsonObject();
        answer.addProperty("chat", chat);
        answer.add("messages", views(page));
        answer.add("receipts", Receipts.of(chat));
        return answer;
    }

    /* Everyone in the conversation with a device online received it now; the author's own devices do not count, and
       someone invisible gives nothing away by being there. */
    private static void markDelivered(String chat, long seq, String author) {
        Set<String> online = new LinkedHashSet<>();
        NetHub.forEachMember(chat, s -> {
            if (!s.id.equals(author) && !s.invisible()) {
                online.add(s.id);
            }
        });
        if (!online.isEmpty()) {
            Thread.startVirtualThread(() -> Receipts.delivered(chat, seq, online, author));
        }
    }

    private static JsonObject read(Session session, JsonObject frame) {
        String chat = canonical(session, Fields.text(frame, "chat"));
        long seq = Math.clamp(Fields.number(frame, "seq", 0), 0, MessageStore.currentSeq());
        long effective = Receipts.read(session.id, chat, seq);
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.read");
        event.addProperty("chat", chat);
        event.addProperty("seq", effective);
        NetHub.toPerson(session.id, event.toString(), session);
        return new JsonObject();
    }

    private static JsonObject typing(Session session, JsonObject frame) {
        String chat = canonical(session, Fields.text(frame, "chat"));
        long now = System.currentTimeMillis();
        Long last = session.typing.get(chat);
        if (session.invisible() || last != null && now - last < TYPING_EVERY_MS) {
            return null;
        }
        if (session.typing.size() >= MAX_TYPING_CHATS) {
            session.typing.clear();
        }
        session.typing.put(chat, now);
        SpaceAccess.requireWrite(session, chat);
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.typing");
        event.addProperty("chat", chat);
        event.addProperty("from", session.id);
        event.addProperty("name", session.name);
        NetHub.toChat(chat, event.toString(), session.id);
        return null;
    }

    /* The summary of every conversation of the person, read in a few queries however many conversations there are. */
    private static JsonObject unread(Session session) {
        Set<String> chats = new LinkedHashSet<>();
        chats.add(NetHub.PUBLIC_GROUP);
        chats.addAll(session.groups);
        chats.addAll(session.channels.keySet());
        chats.addAll(MessageStore.directChats(session.id));
        List<String> all = List.copyOf(chats);
        JsonObject summary = new JsonObject();
        Map<String, Long> caughtUp = new HashMap<>();
        for (int from = 0; from < all.size(); from += UNREAD_BATCH) {
            List<String> batch = all.subList(from, Math.min(all.size(), from + UNREAD_BATCH));
            Map<String, Long> readSeqs = Receipts.readCursors(session.id, batch);
            List<MessageStore.Unread> rows = MessageStore.unread(batch, readSeqs, session.id, UNREAD_CAP, MENTION_WINDOW);
            Map<Long, StoredMessage> last = new HashMap<>();
            MessageStore.bySeq(rows.stream().map(MessageStore.Unread::lastSeq).filter(seq -> seq > 0).toList())
                    .forEach(message -> last.put(message.getSeq(), message));
            for (MessageStore.Unread row : rows) {
                JsonObject entry = new JsonObject();
                entry.addProperty("count", row.count());
                entry.addProperty("mentions", row.mentions());
                entry.addProperty("lastSeq", row.lastSeq());
                entry.addProperty("readSeq", readSeqs.getOrDefault(row.chat(), 0L));
                StoredMessage message = last.get(row.lastSeq());
                if (message != null) {
                    entry.add("last", preview(message));
                }
                summary.add(row.chat(), entry);
                if (row.lastSeq() > 0) {
                    caughtUp.put(row.chat(), row.lastSeq());
                }
            }
        }
        // Coming back online hands this device everything it missed: those messages now count as delivered.
        if (!session.invisible()) {
            Thread.startVirtualThread(() -> Receipts.caughtUp(session.id, caughtUp));
        }
        JsonObject answer = new JsonObject();
        answer.add("chats", summary);
        return answer;
    }

    // The line a list of conversations shows under each name.
    private static JsonObject preview(StoredMessage message) {
        JsonObject last = new JsonObject();
        last.addProperty("from", message.getSender());
        last.addProperty("name", nameOf(message));
        last.addProperty("text", TextRules.preview(message.getText() == null ? "" : message.getText(), LAST_TEXT));
        last.addProperty("ts", message.getTs());
        last.addProperty("attachments", message.getAttachments().size());
        return last;
    }

    static StoredMessage readable(Session session, String id) {
        StoredMessage message = MessageStore.find(id);
        if (message == null || !session.canRead(message.getChat())) {
            throw new Refusal("Mensagem não encontrada.");
        }
        return message;
    }

    static void broadcastUpdate(StoredMessage message) {
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.update");
        event.add("message", view(message));
        NetHub.toChat(message.getChat(), event.toString(), null);
    }

    private static JsonObject messageAnswer(StoredMessage message) {
        JsonObject answer = new JsonObject();
        answer.add("message", view(message));
        return answer;
    }

    static JsonObject view(StoredMessage message) {
        Map<String, StoredMessage> refs = new HashMap<>();
        if (message.getReplyTo() != null) {
            StoredMessage target = MessageStore.find(message.getReplyTo());
            if (target != null) {
                refs.put(target.getId(), target);
            }
        }
        return view(message, refs);
    }

    // Several messages at once, with every answered message resolved by a single extra query.
    static JsonArray views(List<StoredMessage> messages) {
        Map<String, StoredMessage> refs = new HashMap<>();
        messages.forEach(message -> refs.put(message.getId(), message));
        Set<String> missing = new LinkedHashSet<>();
        for (StoredMessage message : messages) {
            if (message.getReplyTo() != null && !refs.containsKey(message.getReplyTo())) {
                missing.add(message.getReplyTo());
            }
        }
        MessageStore.findAll(missing).forEach(message -> refs.put(message.getId(), message));
        JsonArray views = new JsonArray();
        messages.forEach(message -> views.add(view(message, refs)));
        return views;
    }

    /* What a protocol-2 app sees of a message: never the legacy frame, never the address of a preview image. */
    private static JsonObject view(StoredMessage message, Map<String, StoredMessage> refs) {
        JsonObject out = new JsonObject();
        out.addProperty("id", message.getId());
        out.addProperty("seq", message.getSeq());
        out.addProperty("chat", message.getChat());
        out.addProperty("from", message.getSender());
        out.addProperty("name", nameOf(message));
        out.addProperty("ts", message.getTs());
        out.addProperty("edited", message.getEdited());
        out.addProperty("text", message.getText() == null ? "" : message.getText());
        out.addProperty("pinned", message.getPinned());
        if (message.getPinnedBy() != null) {
            out.addProperty("pinnedBy", message.getPinnedBy());
        }
        if (message.isForwarded()) {
            out.addProperty("forwarded", true);
        }
        if (message.getReplyTo() != null) {
            out.addProperty("replyTo", message.getReplyTo());
            // A reply only ever quotes its own conversation: nothing from elsewhere is shown through it.
            StoredMessage target = refs.get(message.getReplyTo());
            out.add("ref", ref(message.getReplyTo(), target != null && target.getChat().equals(message.getChat()) ? target : null));
        }
        JsonArray mentions = new JsonArray();
        message.getMentions().forEach(mentions::add);
        out.add("mentions", mentions);
        JsonArray reactions = new JsonArray();
        message.getReactions().forEach((emoji, users) -> {
            JsonObject reaction = new JsonObject();
            reaction.addProperty("emoji", emoji);
            reaction.addProperty("count", users.size());
            JsonArray who = new JsonArray();
            users.forEach(who::add);
            reaction.add("users", who);
            reactions.add(reaction);
        });
        out.add("reactions", reactions);
        out.add("attachments", GsonAPI.get().toJsonTree(message.getAttachments()));
        JsonArray embeds = new JsonArray();
        for (Embed embed : message.getEmbeds()) {
            JsonObject e = new JsonObject();
            e.addProperty("url", embed.url());
            e.addProperty("title", embed.title());
            e.addProperty("description", embed.description());
            e.addProperty("site", embed.site());
            e.addProperty("color", embed.color());
            e.addProperty("image", embed.imageUrl() != null);
            e.addProperty("imageWidth", embed.imageWidth());
            e.addProperty("imageHeight", embed.imageHeight());
            embeds.add(e);
        }
        out.add("embeds", embeds);
        if (message.getNonce() != null) {
            out.addProperty("nonce", message.getNonce());
        }
        return out;
    }

    private static String nameOf(StoredMessage message) {
        return message.getName() == null ? "Sem nome" : message.getName();
    }

    private static JsonObject ref(String id, StoredMessage target) {
        JsonObject ref = new JsonObject();
        ref.addProperty("id", id);
        if (target == null) {
            ref.addProperty("missing", true);
            return ref;
        }
        String text = target.getText() == null ? "" : target.getText();
        ref.addProperty("seq", target.getSeq());
        ref.addProperty("from", target.getSender());
        ref.addProperty("name", nameOf(target));
        ref.addProperty("text", TextRules.truncate(text, REF_TEXT));
        ref.addProperty("attachments", target.getAttachments().size());
        ref.addProperty("missing", false);
        return ref;
    }

    /* A legacy app's message: routed as before, and also stored in the new format so protocol-2 apps see it. Legacy apps
       know nothing of space channels, and the old frame cannot write to one. */
    static void legacyMessage(Session from, JsonObject frame) {
        JsonElement payload = frame.get("f");
        if (payload == null || !payload.isJsonObject()) {
            return;
        }
        JsonObject f = payload.getAsJsonObject();
        String chat = Fields.text(f, "chat");
        String to = Fields.text(f, "to");
        String id = Fields.text(f, "id");
        boolean directChat = "dm".equals(chat);
        boolean routable = directChat ? Ids.matches(Ids.PERSON, to) : from.groups.contains(chat);
        if (!routable || !id.startsWith(from.id + ":") || id.length() > 80 || !from.id.equals(Fields.text(f, "from")) || !f.has("ts")) {
            return;
        }
        if (AdminService.mutedUntil(from.id) > 0) {
            return;
        }
        String stored = directChat ? direct(from.id, to) : chat;
        StoredMessage message = new StoredMessage();
        message.setId(id);
        message.setChat(stored);
        message.setRecipient(directChat ? to : null);
        message.setSender(from.id);
        String name = Fields.text(f, "name");
        message.setName(TextRules.name(name.isBlank() ? from.name : name));
        message.setTs(System.currentTimeMillis());
        message.setText(TextRules.clamp(TextRules.clean(Fields.text(f, "text"))));
        List<String> mentions = TextRules.mentions(message.getText());
        message.setMentions(mentions.isEmpty() ? null : mentions);
        message.setFrame(f.toString());
        long before = MessageStore.currentSeq();
        StoredMessage saved = MessageStore.insertLegacy(message);
        JsonObject confirmation = new JsonObject();
        confirmation.addProperty("t", "stored");
        confirmation.addProperty("id", id);
        from.send(confirmation.toString());
        if (saved.getSeq() <= before) {
            return;
        }
        String legacy = NetHub.envelope(from.id, f, saved.getSeq()).toString();
        JsonObject event = new JsonObject();
        event.addProperty("t", "chat.new");
        event.add("message", view(saved, Map.of()));
        String modern = event.toString();
        NetHub.forEachMember(stored, session -> {
            if (session.modern()) {
                session.send(modern);
            } else if (!session.id.equals(from.id)) {
                session.send(legacy);
            }
        });
        LinkPreview.schedule(saved);
    }

    static void legacySync(Session session, JsonObject frame) {
        long since = Fields.number(frame, "since", 0);
        for (StoredMessage m : MessageStore.since(since, session.id, Set.copyOf(session.groups))) {
            JsonObject f;
            try {
                f = GsonAPI.get().fromJson(m.getFrame(), JsonObject.class);
            } catch (JsonParseException e) {
                continue;
            }
            session.send(NetHub.envelope(m.getSender(), f, m.getSeq()).toString());
        }
        session.send("{\"t\":\"synced\"}");
    }
}
