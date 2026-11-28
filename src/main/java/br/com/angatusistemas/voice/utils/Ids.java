package br.com.angatusistemas.voice.utils;

import java.util.regex.Pattern;

/**
 * The shape of every identifier the server hands out, so that nothing odd the page or a frame carries is passed along.
 *
 * @author Angatu Sistemas
 */
public final class Ids {

    public static final Pattern PERSON = Pattern.compile("[0-9a-f]{20}");
    public static final Pattern GROUP = Pattern.compile("g_[0-9a-f]{16}");
    public static final Pattern SPACE = Pattern.compile("s_[0-9a-f]{16}");
    public static final Pattern CHANNEL = Pattern.compile("c_[0-9a-f]{16}");
    public static final Pattern ROLE = Pattern.compile("r_[0-9a-f]{8}");
    public static final Pattern MEDIA = Pattern.compile("[0-9a-f]{32}");
    public static final Pattern MESSAGE = Pattern.compile("[0-9A-Za-z:_-]{1,80}");
    // A conversation as the page names it: a direct one by the other person.
    public static final Pattern CHAT = Pattern.compile("publico|g_[0-9a-f]{16}|c_[0-9a-f]{16}|dm:[0-9a-f]{20}");

    private Ids() {
    }

    public static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }
}
