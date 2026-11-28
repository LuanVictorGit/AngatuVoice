package br.com.angatusistemas.voicerelay.utils;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * The shape of every identifier the server accepts or makes, and the secure random source behind the ones it makes.
 *
 * @author Angatu Sistemas
 */
public final class Ids {

    public static final Pattern PERSON = Pattern.compile("[0-9a-f]{20}");
    // A private group proved by its token when connecting; space channels are never proved this way.
    public static final Pattern GROUP = Pattern.compile("g_[0-9a-f]{16}");
    public static final Pattern CHANNEL = Pattern.compile("c_[0-9a-f]{16}");
    public static final Pattern SPACE = Pattern.compile("s_[0-9a-f]{16}");
    public static final Pattern ROLE = Pattern.compile("r_[0-9a-f]{8}");
    public static final Pattern FILE = Pattern.compile("[0-9a-f]{32}");

    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {
    }

    public static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    public static byte[] randomBytes(int count) {
        byte[] random = new byte[count];
        RANDOM.nextBytes(random);
        return random;
    }

    public static String randomHex(int bytes) {
        return HexFormat.of().formatHex(randomBytes(bytes));
    }

    public static String randomToken(int bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(bytes));
    }
}
