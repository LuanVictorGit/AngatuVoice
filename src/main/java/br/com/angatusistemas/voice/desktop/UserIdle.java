package br.com.angatusistemas.voice.desktop;

import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser;

/**
 * How long the keyboard and the mouse have been untouched, as Windows counts it: only the moment of the last input is
 * read, never what was typed.
 *
 * @author Angatu Sistemas
 */
public final class UserIdle {

    private UserIdle() {
    }

    public static long millis() {
        if (!Platform.isWindows()) {
            return 0;
        }
        WinUser.LASTINPUTINFO last = new WinUser.LASTINPUTINFO();
        if (!User32.INSTANCE.GetLastInputInfo(last)) {
            return 0;
        }
        // Both counters are 32-bit and wrap after 49 days: the unsigned difference stays right across the turn.
        return Integer.toUnsignedLong(Kernel32.INSTANCE.GetTickCount() - last.dwTime);
    }
}
