package br.com.angatusistemas.voicerelay.utils;

/**
 * What a member of a space may do, one bit each. The owner holds every bit; everyone else holds the space's default plus
 * what their roles add.
 *
 * @author Angatu Sistemas
 */
public final class Permissions {

    public static final int MANAGE_SPACE = 1;
    public static final int MANAGE_CHANNELS = 2;
    public static final int MANAGE_ROLES = 4;
    public static final int KICK = 8;
    public static final int BAN = 16;
    public static final int MUTE = 32;
    public static final int MANAGE_MESSAGES = 64;
    public static final int SEND = 128;
    public static final int CONNECT_VOICE = 256;
    public static final int INVITE = 512;
    public static final int ALL = 1023;
    public static final int DEFAULT = SEND | CONNECT_VOICE | INVITE;

    private Permissions() {
    }

    public static boolean has(int permissions, int bit) {
        return (permissions & bit) == bit;
    }
}
