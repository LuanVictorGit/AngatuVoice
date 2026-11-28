package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The server does not end a call already going on when someone loses the permission to be in a voice channel, so this app
 * does: while others are in the voice channels of a space that changed, it reads the member list and takes out of those
 * calls whoever may no longer connect. A burst of changes asks once.
 *
 * @author Angatu Sistemas
 */
final class VoiceAccess {

    private static final long GATHER_MS = 300;
    private static final Set<String> WAITING = ConcurrentHashMap.newKeySet();

    private VoiceAccess() {
    }

    static void verify(String space) {
        if (!PeerNetwork.othersInVoice(space).isEmpty() && WAITING.add(space)) {
            CompletableFuture.delayedExecutor(GATHER_MS, TimeUnit.MILLISECONDS).execute(() -> check(space));
        }
    }

    private static void check(String space) {
        // Cleared before asking: a change arriving from here on is not covered by this question and asks again.
        WAITING.remove(space);
        // Only whoever is in a call now is judged: someone arriving later was checked by the server on the way in.
        var present = PeerNetwork.othersInVoice(space);
        if (present.isEmpty()) {
            return;
        }
        JsonObject ask = new JsonObject();
        ask.addProperty("t", "space.members");
        ask.addProperty("space", space);
        PeerNetwork.ask(ask, answer -> SpaceDirectory.space(space).ifPresent(known -> {
            JsonArray members = Json.array(answer, "members");
            SpaceDirectory.memberCount(space, members.size());
            PeerNetwork.removeFromCalls(present, SpaceDirectory.allowedToConnect(known, members));
        }), () -> { });
    }
}
