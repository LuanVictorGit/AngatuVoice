package br.com.angatusistemas.voice.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Tells what an audio file really is from its bytes (WAV, MP3, OGG, FLAC or M4A) and how long it plays, when its headers
 * say so. It trusts no size written in the file: everything is read inside the bytes that actually arrived.
 *
 * @author Angatu Sistemas
 */
public final class AudioProbe {

    private static final int[] MPEG_RATES = {44100, 48000, 32000};
    private static final int[] MPEG1_KBPS = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320};
    private static final int[] MPEG2_KBPS = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160};
    private static final int OPUS_CLOCK = 48_000;
    private static final int OGG_HEADER = 27;
    private static final int STREAMINFO = 34;

    private AudioProbe() {
    }

    public static Optional<Audio> inspect(byte[] data) {
        if (matches(data, 0, "RIFF") && matches(data, 8, "WAVE")) {
            return wav(data);
        }
        if (matches(data, 0, "OggS")) {
            return ogg(data);
        }
        if (matches(data, 4, "ftyp")) {
            return mp4(data);
        }
        // Tags may sit before the audio of an MP3, and of some FLAC files.
        int start = afterTags(data);
        return matches(data, start, "fLaC") ? flac(data, start) : mp3(data, start);
    }

    private static Optional<Audio> wav(byte[] d) {
        long bytesPerSecond = 0;
        long samples = 0;
        long at = 12;
        while (at + 8 <= d.length) {
            int chunk = (int) at;
            long size = u32le(d, chunk + 4);
            int body = chunk + 8;
            if (matches(d, chunk, "fmt ") && size >= 16 && body + 16 <= d.length) {
                int encoding = u16le(d, body);
                boolean plain = encoding == 1 || encoding == 3 || encoding == 0xFFFE;
                // For plain samples the rate and the block size say it all; the average field can say anything.
                bytesPerSecond = plain ? u32le(d, body + 4) * u16le(d, body + 12) : u32le(d, body + 8);
            } else if (matches(d, chunk, "data")) {
                samples = Math.min(size, d.length - body);
            }
            at = body + size + (size & 1);
        }
        return bytesPerSecond > 0 && samples > 0
                ? Optional.of(new Audio(Format.WAV, OptionalLong.of(samples * 1000 / bytesPerSecond)))
                : Optional.empty();
    }

    private static Optional<Audio> flac(byte[] d, int start) {
        int info = start + 8;
        if (info + STREAMINFO > d.length || (d[start + 4] & 0x7F) != 0) {
            return Optional.empty();
        }
        int rate = flacRate(d, info);
        long total = (long) (d[info + 13] & 0x0F) << 32 | u32be(d, info + 14);
        if (rate == 0) {
            return Optional.empty();
        }
        // Zero samples means the encoder did not know the length when it wrote the header.
        return Optional.of(new Audio(Format.FLAC, total == 0 ? OptionalLong.empty() : OptionalLong.of(total * 1000 / rate)));
    }

    private static int flacRate(byte[] d, int info) {
        return u8(d, info + 10) << 12 | u8(d, info + 11) << 4 | u8(d, info + 12) >>> 4;
    }

    private static Optional<Audio> ogg(byte[] d) {
        if (d.length < OGG_HEADER || d[4] != 0) {
            return Optional.empty();
        }
        int first = OGG_HEADER + u8(d, 26);
        long rate = 0;
        long skip = 0;
        if (matches(d, first, "\u0001vorbis") && first + 16 <= d.length) {
            rate = u32le(d, first + 12);
        } else if (matches(d, first, "OpusHead") && first + 12 <= d.length) {
            rate = OPUS_CLOCK;
            skip = u16le(d, first + 10);
        } else if (matches(d, first, "\u007FFLAC") && matches(d, first + 9, "fLaC") && first + 17 + STREAMINFO <= d.length) {
            rate = flacRate(d, first + 17);
        }
        if (rate == 0) {
            return Optional.empty();
        }
        long end = lastPosition(d, u32le(d, 14));
        OptionalLong duration = end < 0 || end > Long.MAX_VALUE / 1000
                ? OptionalLong.empty() : OptionalLong.of(Math.max(0, end - skip) * 1000 / rate);
        return Optional.of(new Audio(Format.OGG, duration));
    }

    /* The position written in the last page of the stream is its length in samples; -1 marks a page that ends no packet. */
    private static long lastPosition(byte[] d, long serial) {
        for (int at = d.length - OGG_HEADER; at >= 0; at--) {
            if (matches(d, at, "OggS") && d[at + 4] == 0 && u32le(d, at + 14) == serial) {
                long position = u32le(d, at + 6) | u32le(d, at + 10) << 32;
                if (position != -1) {
                    return position;
                }
            }
        }
        return -1;
    }

    private static Optional<Audio> mp4(byte[] d) {
        List<Box> movie = boxes(d, 0, d.length, "moov");
        if (movie.isEmpty()) {
            return Optional.empty();
        }
        Box moov = movie.getFirst();
        boolean sound = false;
        for (Box track : boxes(d, moov.from(), moov.to(), "trak")) {
            for (Box media : boxes(d, track.from(), track.to(), "mdia")) {
                for (Box handler : boxes(d, media.from(), media.to(), "hdlr")) {
                    if (matches(d, handler.from() + 8, "vide")) {
                        return Optional.empty();
                    }
                    sound |= matches(d, handler.from() + 8, "soun");
                }
            }
        }
        List<Box> header = boxes(d, moov.from(), moov.to(), "mvhd");
        return sound ? Optional.of(new Audio(Format.M4A, header.isEmpty() ? OptionalLong.empty() : movieLength(d, header.getFirst())))
                : Optional.empty();
    }

    private static OptionalLong movieLength(byte[] d, Box mvhd) {
        int at = mvhd.from();
        boolean wide = at < mvhd.to() && d[at] == 1;
        if (at + (wide ? 32 : 20) > mvhd.to()) {
            return OptionalLong.empty();
        }
        long scale = u32be(d, at + (wide ? 20 : 12));
        long length = wide ? u32be(d, at + 24) << 32 | u32be(d, at + 28) : u32be(d, at + 16);
        // Zero is a file written in fragments, and all ones one whose writer did not know.
        boolean unknown = scale == 0 || length <= 0 || (!wide && length == 0xFFFFFFFFL) || length > Long.MAX_VALUE / 1000;
        return unknown ? OptionalLong.empty() : OptionalLong.of(length * 1000 / scale);
    }

    private static List<Box> boxes(byte[] d, int from, int to, String type) {
        List<Box> found = new ArrayList<>();
        long at = from;
        while (at + 8 <= to) {
            int box = (int) at;
            long size = u32be(d, box);
            int header = 8;
            if (size == 1 && at + 16 <= to) {
                size = u32be(d, box + 8) << 32 | u32be(d, box + 12);
                header = 16;
            } else if (size == 0) {
                size = to - at;
            }
            if (size < header || size > to - at) {
                break;
            }
            if (matches(d, box + 4, type)) {
                found.add(new Box(box + header, (int) (at + size)));
            }
            at += size;
        }
        return found;
    }

    private static Optional<Audio> mp3(byte[] d, int start) {
        int at = start;
        while (at < d.length && d[at] == 0) {
            at++;
        }
        Frame first = frame(d, at);
        // Two bytes of any file can look like a frame header; a second one exactly where the first ends does not happen by chance.
        if (first == null || (at + first.length() + 4 <= d.length && frame(d, at + first.length()) == null)) {
            return Optional.empty();
        }
        double seconds = 0;
        while (at + 4 <= d.length && !matches(d, at, "TAG")) {
            Frame next = frame(d, at);
            if (next == null) {
                at++;
            } else {
                seconds += (double) next.samples() / next.rate();
                at += next.length();
            }
        }
        return Optional.of(new Audio(Format.MP3, OptionalLong.of(Math.round(seconds * 1000))));
    }

    /* An MPEG audio frame of layer III, or null when the four bytes at this place are not one. */
    private static Frame frame(byte[] d, int at) {
        if (at + 4 > d.length || u8(d, at) != 0xFF || (d[at + 1] & 0xE0) != 0xE0) {
            return null;
        }
        int version = d[at + 1] >> 3 & 3;
        int layer = d[at + 1] >> 1 & 3;
        int bitrate = u8(d, at + 2) >> 4;
        int rate = d[at + 2] >> 2 & 3;
        if (version == 1 || layer != 1 || bitrate == 0 || bitrate == 15 || rate == 3) {
            return null;
        }
        boolean mpeg1 = version == 3;
        int hertz = MPEG_RATES[rate] >> (mpeg1 ? 0 : version == 2 ? 1 : 2);
        int samples = mpeg1 ? 1152 : 576;
        int length = samples / 8 * (mpeg1 ? MPEG1_KBPS : MPEG2_KBPS)[bitrate] * 1000 / hertz + (d[at + 2] >> 1 & 1);
        return new Frame(length, samples, hertz);
    }

    /* Where the audio begins: past every ID3v2 tag at the front of the file. */
    private static int afterTags(byte[] d) {
        long at = 0;
        while (at + 10 <= d.length && matches(d, (int) at, "ID3")) {
            int tag = (int) at;
            long size = (long) (d[tag + 6] & 0x7F) << 21 | (d[tag + 7] & 0x7F) << 14 | (d[tag + 8] & 0x7F) << 7 | d[tag + 9] & 0x7F;
            at += 10 + size + ((d[tag + 5] & 0x10) != 0 ? 10 : 0);
        }
        return (int) Math.min(at, d.length);
    }

    // Signatures are plain ASCII, so each character is one byte.
    private static boolean matches(byte[] d, int at, String signature) {
        if (at < 0 || at > d.length - signature.length()) {
            return false;
        }
        for (int i = 0; i < signature.length(); i++) {
            if (d[at + i] != (byte) signature.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static int u8(byte[] d, int at) {
        return d[at] & 0xFF;
    }

    private static int u16le(byte[] d, int at) {
        return u8(d, at) | u8(d, at + 1) << 8;
    }

    private static long u32le(byte[] d, int at) {
        return (u16le(d, at) | (long) u16le(d, at + 2) << 16);
    }

    private static long u32be(byte[] d, int at) {
        return (long) u8(d, at) << 24 | u8(d, at + 1) << 16 | u8(d, at + 2) << 8 | u8(d, at + 3);
    }

    public enum Format {

        WAV("audio/wav"), MP3("audio/mpeg"), OGG("audio/ogg"), FLAC("audio/flac"), M4A("audio/mp4");

        private final String contentType;

        Format(String contentType) {
            this.contentType = contentType;
        }

        public String contentType() {
            return contentType;
        }
    }

    public record Audio(Format format, OptionalLong durationMs) {
    }

    private record Box(int from, int to) {
    }

    private record Frame(int length, int samples, int rate) {
    }
}
