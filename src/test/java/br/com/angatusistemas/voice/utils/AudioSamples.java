package br.com.angatusistemas.voice.utils;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal audio files built byte by byte, with the headers a real encoder writes, for the sound tests.
 *
 * @author Angatu Sistemas
 */
public final class AudioSamples {

    private static final int MP3_FRAME = 417;

    private AudioSamples() {
    }

    /* Mono, 8 bits, 8 kHz: one second is 8000 bytes. */
    public static byte[] wav(double seconds) {
        int samples = (int) Math.round(seconds * 8000);
        ByteBuffer b = ByteBuffer.allocate(44 + samples).order(ByteOrder.LITTLE_ENDIAN);
        b.put(ascii("RIFF")).putInt(36 + samples).put(ascii("WAVE"));
        b.put(ascii("fmt ")).putInt(16).putShort((short) 1).putShort((short) 1).putInt(8000).putInt(8000)
                .putShort((short) 1).putShort((short) 8);
        b.put(ascii("data")).putInt(samples);
        return b.array();
    }

    /* MPEG-1 layer III, 128 kbps, 44.1 kHz: each frame plays 1152 samples. */
    public static byte[] mp3(int frames) {
        ByteBuffer b = ByteBuffer.allocate(frames * MP3_FRAME);
        for (int i = 0; i < frames; i++) {
            b.position(i * MP3_FRAME);
            b.put(new byte[] {(byte) 0xFF, (byte) 0xFB, (byte) 0x90, 0x00});
        }
        return b.array();
    }

    public static byte[] taggedMp3(int frames) {
        return join(new byte[] {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 100}, new byte[100], mp3(frames));
    }

    public static byte[] flac(long totalSamples) {
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 34 + 64);
        b.put(ascii("fLaC")).putInt(0x80000022);
        b.putShort((short) 4096).putShort((short) 4096).put(new byte[6]);
        // 20 bits of rate, 3 of channels, 5 of bits per sample, 36 of total samples.
        b.putLong((long) 44100 << 44 | (long) 1 << 41 | (long) 15 << 36 | totalSamples);
        return b.array();
    }

    public static byte[] vorbis(double seconds) {
        ByteBuffer head = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        head.put((byte) 1).put(ascii("vorbis")).putInt(0).put((byte) 2).putInt(44100);
        return join(oggPage(0, head.array()), oggPage((long) (seconds * 44100), new byte[200]));
    }

    public static byte[] opus(double seconds) {
        ByteBuffer head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN);
        head.put(ascii("OpusHead")).put((byte) 1).put((byte) 2).putShort((short) 312).putInt(48000);
        return join(oggPage(0, head.array()), oggPage((long) (seconds * 48000) + 312, new byte[200]));
    }

    public static byte[] m4a(double seconds) {
        return movie(seconds, "soun");
    }

    public static byte[] video() {
        return movie(2, "vide");
    }

    private static byte[] movie(double seconds, String handler) {
        byte[] ftyp = box("ftyp", join(ascii("M4A "), new byte[4], ascii("M4A isom")));
        ByteBuffer header = ByteBuffer.allocate(100);
        header.putInt(0).putInt(0).putInt(0).putInt(1000).putInt((int) (seconds * 1000));
        byte[] hdlr = box("hdlr", join(new byte[8], ascii(handler), new byte[13]));
        byte[] moov = box("moov", join(box("mvhd", header.array()), box("trak", box("mdia", hdlr))));
        // The index after the audio, as an encoder that writes in one pass leaves it.
        return join(ftyp, box("mdat", new byte[256]), moov);
    }

    private static byte[] box(String type, byte[] body) {
        return ByteBuffer.allocate(8 + body.length).putInt(8 + body.length).put(ascii(type)).put(body).array();
    }

    private static byte[] oggPage(long position, byte[] payload) {
        ByteBuffer b = ByteBuffer.allocate(28 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
        b.put(ascii("OggS")).put((byte) 0).put((byte) 0).putLong(position).putInt(7).putInt(0).putInt(0)
                .put((byte) 1).put((byte) payload.length).put(payload);
        return b.array();
    }

    public static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
