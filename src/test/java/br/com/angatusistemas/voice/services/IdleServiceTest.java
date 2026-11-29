package br.com.angatusistemas.voice.services;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.com.angatusistemas.voice.desktop.UserIdle;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Going away by itself: after the chosen time without input, never during a call, and never when turned off.
 *
 * @author Angatu Sistemas
 */
class IdleServiceTest {

    private static final long MINUTE = 60_000;

    @Test
    void awayFollowsTheChosenTimeAndTheCall() {
        SettingsService.update(Map.of("presence.idleMinutes", "10"));
        IdleService.update(10 * MINUTE - 1, false);
        assertFalse(IdleService.away(), "not long enough yet");
        IdleService.update(10 * MINUTE, false);
        assertTrue(IdleService.away());
        IdleService.update(0, false);
        assertFalse(IdleService.away(), "back as soon as something is touched");

        IdleService.update(60 * MINUTE, true);
        assertFalse(IdleService.away(), "talking is being there");

        IdleService.update(60 * MINUTE, false);
        SettingsService.update(Map.of("presence.idleMinutes", "0"));
        IdleService.update(60 * MINUTE, false);
        assertFalse(IdleService.away(), "turned off");
    }

    @Test
    void windowsAnswersHowLongTheInputHasRested() {
        long idle = UserIdle.millis();
        assertTrue(idle >= 0 && idle < 60L * 24 * 60 * MINUTE, "a plausible time: " + idle);
    }
}
