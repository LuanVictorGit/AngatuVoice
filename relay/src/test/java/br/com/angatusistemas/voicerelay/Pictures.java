package br.com.angatusistemas.voicerelay;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Small but structurally real WebP and GIF files for the tests, still and animated.
 *
 * @author Angatu Sistemas
 */
final class Pictures {

    private Pictures() {
    }

    static byte[] gif(int width, int height, int frames) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("GIF89a".getBytes(StandardCharsets.US_ASCII));
        le16(out, width);
        le16(out, height);
        out.writeBytes(new byte[] {(byte) 0x80, 0, 0});
        out.writeBytes(new byte[] {0, 0, 0, -1, -1, -1});
        for (int i = 0; i < frames; i++) {
            out.writeBytes(new byte[] {0x21, (byte) 0xF9, 4, 0, 10, 0, 0, 0});
            out.write(0x2C);
            le16(out, 0);
            le16(out, 0);
            le16(out, width);
            le16(out, height);
            out.write(0);
            out.writeBytes(new byte[] {2, 2, 0x4C, 0x01, 0});
        }
        out.write(0x3B);
        return out.toByteArray();
    }

    static byte[] webp(int width, int height) {
        return webp(width, height, 0);
    }

    static byte[] webp(int width, int height, int padding) {
        return riff(chunk("VP8L", vp8l(width, height, 8 + padding)));
    }

    static byte[] animatedWebp(int width, int height) {
        return animatedWebp(width, height, width, height);
    }

    /* An animation whose frames declare one size while the pictures inside them say another. */
    static byte[] animatedWebp(int width, int height, int pictureWidth, int pictureHeight) {
        ByteArrayOutputStream canvas = new ByteArrayOutputStream();
        canvas.writeBytes(new byte[] {0x02, 0, 0, 0});
        le24(canvas, width - 1);
        le24(canvas, height - 1);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        le24(frame, 0);
        le24(frame, 0);
        le24(frame, width - 1);
        le24(frame, height - 1);
        le24(frame, 100);
        frame.write(0);
        frame.writeBytes(chunk("ALPH", new byte[3]));
        frame.writeBytes(chunk("VP8L", vp8l(pictureWidth, pictureHeight, 8)));
        return riff(chunk("VP8X", canvas.toByteArray()), chunk("ANIM", new byte[6]), chunk("ANMF", frame.toByteArray()),
                chunk("ANMF", frame.toByteArray()));
    }

    private static byte[] vp8l(int width, int height, int length) {
        byte[] data = new byte[length];
        data[0] = 0x2F;
        int w = width - 1;
        int h = height - 1;
        data[1] = (byte) w;
        data[2] = (byte) ((w >> 8) & 0x3F | (h & 0x03) << 6);
        data[3] = (byte) (h >> 2);
        data[4] = (byte) ((h >> 10) & 0x0F);
        return data;
    }

    private static byte[] chunk(String name, byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(name.getBytes(StandardCharsets.US_ASCII));
        le32(out, data.length);
        out.writeBytes(data);
        if ((data.length & 1) == 1) {
            out.write(0);
        }
        return out.toByteArray();
    }

    private static byte[] riff(byte[]... chunks) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes("WEBP".getBytes(StandardCharsets.US_ASCII));
        for (byte[] chunk : chunks) {
            body.writeBytes(chunk);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        le32(out, body.size());
        out.writeBytes(body.toByteArray());
        return out.toByteArray();
    }

    private static void le16(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }

    private static void le24(ByteArrayOutputStream out, int value) {
        le16(out, value);
        out.write((value >> 16) & 0xFF);
    }

    private static void le32(ByteArrayOutputStream out, int value) {
        le24(out, value);
        out.write((value >>> 24) & 0xFF);
    }
}
