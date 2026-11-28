package br.com.angatusistemas.voicerelay.utils;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What an uploaded file really is, read from its first bytes rather than from what the app claims, and the size of an
 * image read from its own header. Only WebP and GIF images are accepted: the app converts every other image to WebP.
 *
 * @author Angatu Sistemas
 */
public final class MediaInfo {

    public static final int HEAD_BYTES = 64;

    private static final Pattern SAFE_TYPE = Pattern.compile("(application|text|font|model)/[a-z0-9.+-]{1,80}");

    private MediaInfo() {
    }

    public static Media sniff(byte[] head, int length, String declared) {
        if (startsWith(head, length, 0, 0x89, 'P', 'N', 'G')) {
            return Media.refused("Imagens PNG não são aceitas. Atualize o app para enviar a imagem convertida.");
        }
        if (startsWith(head, length, 0, 0xFF, 0xD8, 0xFF)) {
            return Media.refused("Imagens JPEG não são aceitas. Atualize o app para enviar a imagem convertida.");
        }
        if (isBmp(head, length)) {
            return Media.refused("Imagens BMP não são aceitas. Atualize o app para enviar a imagem convertida.");
        }
        if (startsWith(head, length, 0, 'R', 'I', 'F', 'F') && startsWith(head, length, 8, 'W', 'E', 'B', 'P')) {
            return webp(head, length);
        }
        if (startsWith(head, length, 0, 'G', 'I', 'F', '8') && length >= 10) {
            return new Media("image/gif", le16(head, 6), le16(head, 8), null);
        }
        String claimed = declared == null ? "" : declared.toLowerCase(Locale.ROOT).split(";", 2)[0].strip();
        String media = mediaType(head, length, claimed.startsWith("audio/"));
        if (media != null) {
            return new Media(media, 0, 0, null);
        }
        boolean safe = SAFE_TYPE.matcher(claimed).matches() && !claimed.contains("html") && !claimed.contains("xml")
                && !claimed.contains("javascript");
        return new Media(safe ? claimed : "application/octet-stream", 0, 0, null);
    }

    private static Media webp(byte[] h, int length) {
        if (length < 30) {
            return Media.refused("A imagem WebP está corrompida.");
        }
        int[] size = null;
        if (startsWith(h, length, 12, 'V', 'P', '8', ' ')) {
            size = vp8Size(h, 20);
        } else if (startsWith(h, length, 12, 'V', 'P', '8', 'L')) {
            size = vp8lSize(h, 20);
        } else if (startsWith(h, length, 12, 'V', 'P', '8', 'X')) {
            size = vp8xSize(h, 20);
        }
        if (size == null || size[0] <= 0 || size[1] <= 0) {
            return Media.refused("A imagem WebP está corrompida.");
        }
        if (size[0] > 2560 || size[1] > 2560) {
            return Media.refused("A imagem passa de 2.560 pixels. Atualize o app para enviá-la reduzida.");
        }
        return new Media("image/webp", size[0], size[1], null);
    }

    // Width and height from the data of each kind of WebP picture chunk, starting at its first byte; null when damaged.
    static int[] vp8Size(byte[] data, int at) {
        boolean signed = (data[at + 3] & 0xFF) == 0x9D && data[at + 4] == 0x01 && data[at + 5] == 0x2A;
        return signed ? new int[]{le16(data, at + 6) & 0x3FFF, le16(data, at + 8) & 0x3FFF} : null;
    }

    static int[] vp8lSize(byte[] data, int at) {
        if ((data[at] & 0xFF) != 0x2F) {
            return null;
        }
        int b0 = data[at + 1] & 0xFF;
        int b1 = data[at + 2] & 0xFF;
        int b2 = data[at + 3] & 0xFF;
        int b3 = data[at + 4] & 0xFF;
        return new int[]{1 + (((b1 & 0x3F) << 8) | b0), 1 + (((b3 & 0x0F) << 10) | (b2 << 2) | ((b1 & 0xC0) >> 6))};
    }

    static int[] vp8xSize(byte[] data, int at) {
        return new int[]{1 + le24(data, at + 4), 1 + le24(data, at + 7)};
    }

    /* WebM and MP4 hold sound or picture alike: a recording the app declares as audio stays audio, everything else is video. */
    private static String mediaType(byte[] h, int length, boolean audio) {
        if (startsWith(h, length, 4, 'f', 't', 'y', 'p')) {
            return audio || startsWith(h, length, 8, 'M', '4', 'A') ? "audio/mp4" : "video/mp4";
        }
        if (startsWith(h, length, 0, 0x1A, 0x45, 0xDF, 0xA3)) {
            return audio ? "audio/webm" : "video/webm";
        }
        if (startsWith(h, length, 0, 'O', 'g', 'g', 'S')) {
            return "audio/ogg";
        }
        if (startsWith(h, length, 0, 'R', 'I', 'F', 'F') && startsWith(h, length, 8, 'W', 'A', 'V', 'E')) {
            return "audio/wav";
        }
        if (startsWith(h, length, 0, 'f', 'L', 'a', 'C')) {
            return "audio/flac";
        }
        if (startsWith(h, length, 0, 'I', 'D', '3') || (length >= 2 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xE6) == 0xE2)) {
            return "audio/mpeg";
        }
        if (startsWith(h, length, 0, '%', 'P', 'D', 'F')) {
            return "application/pdf";
        }
        return null;
    }

    /* "BM" alone starts plenty of text files: a real bitmap also has its reserved header bytes at zero. */
    private static boolean isBmp(byte[] h, int length) {
        return length >= 14 && h[0] == 'B' && h[1] == 'M' && h[6] == 0 && h[7] == 0 && h[8] == 0 && h[9] == 0;
    }

    private static boolean startsWith(byte[] h, int length, int offset, int... expected) {
        if (length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((h[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }

    static int le16(byte[] h, int offset) {
        return (h[offset] & 0xFF) | (h[offset + 1] & 0xFF) << 8;
    }

    static int le24(byte[] h, int offset) {
        return (h[offset] & 0xFF) | (h[offset + 1] & 0xFF) << 8 | (h[offset + 2] & 0xFF) << 16;
    }

    public static boolean inline(String type) {
        return type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/");
    }

    public record Media(String type, int width, int height, String refusal) {

        static Media refused(String reason) {
            return new Media(null, 0, 0, reason);
        }
    }
}
