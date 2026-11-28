package br.com.angatusistemas.voicerelay.services;

import br.com.angatusistemas.voicerelay.entities.StoredMessage;
import br.com.angatusistemas.voicerelay.utils.Fields;
import br.com.angatusistemas.voicerelay.utils.Ids;
import br.com.angatusistemas.voicerelay.utils.TextRules;
import br.com.angatusistemas.voicerelay.utils.TokenBuckets;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Searching the text of messages, without regard to capitals or accents, only in conversations the person reads. It walks
 * history newest first in small pages, so memory stays flat, and stops after a bounded number of messages, handing back
 * where to carry on.
 *
 * @author Angatu Sistemas
 */
public final class SearchService {

    private static final int MIN_QUERY = 2;
    private static final int MAX_QUERY = 100;
    private static final int MAX_RESULTS = 50;
    private static final int SCANNED_PER_REQUEST = 20_000;
    private static final int PAGE = 250;
    private static final long WAIT_SECONDS = 1;
    private static final TokenBuckets REQUESTS = new TokenBuckets(10, 0.5);
    // Only a few searches read history at once, whoever asks: the memory they use together stays bounded.
    private static final Semaphore RUNNING = new Semaphore(2);

    private SearchService() {
    }

    static void sweep() {
        REQUESTS.sweep();
    }

    static JsonObject search(Session session, JsonObject frame) {
        String query = Fields.text(frame, "q").strip();
        if (query.length() < MIN_QUERY || query.length() > MAX_QUERY) {
            throw new Refusal("Busque com 2 a 100 caracteres.");
        }
        String needle = TextRules.fold(query);
        if (needle.isBlank()) {
            throw new Refusal("Busque com 2 a 100 caracteres.");
        }
        String wanted = Fields.text(frame, "chat");
        String chat = wanted.isEmpty() ? null : ChatService.canonical(session, wanted);
        String from = Fields.text(frame, "from");
        if (!from.isEmpty() && !Ids.matches(Ids.PERSON, from)) {
            throw new Refusal("Pessoa inválida.");
        }
        long before = Fields.number(frame, "before", 0);
        int limit = (int) Math.clamp(Fields.number(frame, "limit", MAX_RESULTS), 1, MAX_RESULTS);
        if (!REQUESTS.take(session.id)) {
            throw new Refusal("Muitas buscas em pouco tempo. Espere alguns segundos e tente de novo.");
        }
        try {
            if (!RUNNING.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new Refusal("O servidor está ocupado com outras buscas. Tente de novo.");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refusal("A busca foi interrompida. Tente de novo.");
        }
        try {
            return scan(session, needle, chat, from.isEmpty() ? null : from, before > 0 ? before : Long.MAX_VALUE, limit);
        } finally {
            RUNNING.release();
        }
    }

    private static JsonObject scan(Session session, String needle, String chat, String from, long before, int limit) {
        List<String> found = new ArrayList<>(limit);
        long cursor = before;
        int scanned = 0;
        long next = 0;
        while (next == 0) {
            List<MessageStore.Candidate> page = MessageStore.candidates(chat, from, cursor, PAGE);
            for (MessageStore.Candidate candidate : page) {
                cursor = candidate.seq();
                scanned++;
                if (session.canRead(candidate.chat()) && (from == null || from.equals(candidate.sender())) && candidate.text() != null
                        && TextRules.fold(TextRules.withoutMentions(candidate.text())).contains(needle)) {
                    found.add(candidate.id());
                }
                if (found.size() == limit || scanned == SCANNED_PER_REQUEST) {
                    next = cursor;
                    break;
                }
            }
            if (page.size() < PAGE) {
                break;
            }
        }
        // Read again before showing: a message deleted meanwhile, or a channel left, drops out.
        List<StoredMessage> messages = new ArrayList<>(MessageStore.findAll(found));
        messages.removeIf(message -> !session.canRead(message.getChat()));
        messages.sort(Comparator.comparingLong(StoredMessage::getSeq).reversed());
        JsonObject answer = new JsonObject();
        answer.add("messages", ChatService.views(messages));
        answer.addProperty("next", next);
        return answer;
    }
}
