package br.com.angatusistemas.voice.services;

import br.com.angatusistemas.voice.desktop.UserIdle;
import java.util.Map;

/**
 * Whether the person is away from this computer: nothing typed or moved for the time chosen in the settings, and no call
 * going on. The server is told only when it changes, and decides how the person seems to the others.
 *
 * @author Angatu Sistemas
 */
public final class IdleService {

    private static final long CHECK_EVERY_MS = 5_000;
    private static final long MINUTE_MS = 60_000;

    private static volatile boolean away;
    private static long lastCheck;

    private IdleService() {
    }

    public static boolean away() {
        return away;
    }

    // Called by the one timer of the network, so the time of the last check needs no guard.
    static void tick(long now) {
        if (now - lastCheck >= CHECK_EVERY_MS) {
            lastCheck = now;
            update(UserIdle.millis(), !CallService.own().isEmpty());
        }
    }

    static void update(long idleMillis, boolean inCall) {
        int minutes = SettingsService.number("presence.idleMinutes");
        boolean next = minutes > 0 && !inCall && idleMillis >= minutes * MINUTE_MS;
        if (next != away) {
            away = next;
            PeerNetwork.away(next);
            LiveHub.emit("presence.away", Map.of("away", next));
        }
    }
}
