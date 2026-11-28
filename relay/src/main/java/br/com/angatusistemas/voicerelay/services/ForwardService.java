package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.lib.database.Saveable;
import br.com.angatusistemas.voicerelay.entities.Attachment;
import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.entities.StoredMessage.AttachmentRef;
import br.com.angatusistemas.voicerelay.utils.Fields;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Forwarding a message to other conversations: its text and its own copies of the files, written by the person who
 * forwards. It takes reading rights where the message is and writing rights everywhere it goes, all or nothing.
 *
 * @author Angatu Sistemas
 */
public final class ForwardService {

    private static final int MAX_DESTINATIONS = 5;

    private ForwardService() {
    }

    static JsonObject forward(Session session, JsonObject frame) {
        AdminService.requireNotMuted(session.id);
        StoredMessage source = ChatService.readable(session, Fields.text(frame, "id"));
        String nonce = ChatService.nonce(frame);
        List<String> wanted = Fields.strings(frame, "chats", MAX_DESTINATIONS);
        if (wanted.isEmpty() || wanted.size() > MAX_DESTINATIONS) {
            throw new Refusal("Escolha de 1 a 5 conversas para encaminhar.");
        }
        Set<String> destinations = new LinkedHashSet<>();
        for (String chat : wanted) {
            String canonical = ChatService.canonical(session, chat);
            SpaceAccess.requireWrite(session, canonical);
            destinations.add(canonical);
        }
        // Each destination has its own nonce, so asking again after a lost answer creates nothing twice.
        Map<String, StoredMessage> results = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>(destinations.size());
        for (String chat : destinations) {
            StoredMessage sent = MessageStore.findByNonce(session.id, nonce + "." + chat);
            results.put(chat, sent);
            if (sent == null) {
                missing.add(chat);
            }
        }
        if (!missing.isEmpty()) {
            send(session, source, nonce, missing).forEach(message -> results.put(message.getChat(), message));
        }
        JsonObject answer = new JsonObject();
        answer.add("messages", ChatService.views(List.copyOf(results.values())));
        return answer;
    }

    private static List<StoredMessage> send(Session session, StoredMessage source, String nonce, List<String> chats) {
        List<AttachmentRef> files = source.getAttachments().stream().filter(ref -> !ref.expired()).toList();
        String text = source.getText() == null ? "" : source.getText();
        List<List<Attachment>> copies = new ArrayList<>(chats.size());
        boolean[] stored = new boolean[1];
        try {
            if (!session.allowSend(chats.size())) {
                throw new Refusal(ChatService.TOO_FAST);
            }
            for (int i = 0; i < chats.size(); i++) {
                copies.add(AttachmentStore.copy(files, session.id));
            }
            if (text.isEmpty() && copies.getFirst().isEmpty()) {
                throw new Refusal("Não há o que encaminhar: os anexos desta mensagem expiraram.");
            }
            List<StoredMessage> messages = Saveable.computeInTransaction(() -> {
                // Deleted while its files were being copied: there is nothing left to forward.
                if (MessageStore.find(source.getId()) == null) {
                    throw new Refusal("Mensagem não encontrada.");
                }
                List<StoredMessage> inserted = new ArrayList<>(chats.size());
                for (int i = 0; i < chats.size(); i++) {
                    String chat = chats.get(i);
                    SpaceAccess.requireWrite(session, chat);
                    if (MessageStore.findByNonce(session.id, nonce + "." + chat) != null) {
                        throw new Refusal("Esta mensagem já está sendo encaminhada.");
                    }
                    StoredMessage message = ChatService.draft(session, chat, text, nonce + "." + chat);
                    message.setForwarded(true);
                    message.setEmbeds(source.getEmbeds().isEmpty() ? null : source.getEmbeds());
                    List<Attachment> own = copies.get(i);
                    message.setAttachments(own.isEmpty() ? null : own.stream().map(AttachmentStore::ref).toList());
                    MessageStore.insert(message);
                    for (Attachment attachment : own) {
                        attachment.setMessage(message.getId());
                        attachment.setChat(chat);
                    }
                    Saveable.saveAll(own);
                    inserted.add(message);
                }
                return inserted;
            });
            stored[0] = true;
            // Only a copy of the bytes takes room; another name for them does not.
            AttachmentStore.added(copies.stream().flatMap(List::stream).filter(copy -> copy.getContent() == null)
                    .mapToLong(Attachment::getSize).sum());
            messages.forEach(ChatService::publish);
            return messages;
        } finally {
            if (!stored[0]) {
                AttachmentStore.discardCopies(copies.stream().flatMap(List::stream).toList());
            }
        }
    }
}
