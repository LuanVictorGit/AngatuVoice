package br.com.angatusistemas.voicerelay.utils;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Reads a profile picture from disk by its own structure: only WebP and GIF, still or animated, with the size of the
 * canvas every frame fits in. Anything damaged, only dressed up as one of the two, with a frame that is not the size it
 * declares or with more frames than a real animation has, is not an image.
 *
 * @author Angatu Sistemas
 */
public final class ProfileImage {

    // Far past any real animation of this size; thousands of tiny frames cost the app that draws them, not the sender.
    public static final int MAX_FRAMES = 1500;

    private ProfileImage() {
    }

    public static Optional<Image> inspect(Path file) throws IOException {
        long size = Files.size(file);
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            byte[] start = in.readNBytes(12);
            if (start.length < 12) {
                return Optional.empty();
            }
            if (start[0] == 'G' && start[1] == 'I' && start[2] == 'F' && start[3] == '8' && (start[4] == '7' || start[4] == '9')
                    && start[5] == 'a') {
                return gif(in, start);
            }
            if (ascii(start, 0, "RIFF") && ascii(start, 8, "WEBP")) {
                return webp(in, le32(start, 4), size);
            }
            return Optional.empty();
        } catch (EOFException e) {
            return Optional.empty();
        }
    }

    // The first 12 bytes hold the signature and the canvas size; one byte of the screen descriptor is left to read.
    private static Optional<Image> gif(InputStream in, byte[] start) throws IOException {
        int width = MediaInfo.le16(start, 6);
        int height = MediaInfo.le16(start, 8);
        int flags = start[10] & 0xFF;
        skip(in, 1);
        if ((flags & 0x80) != 0) {
            skip(in, 3L << ((flags & 7) + 1));
        }
        int frames = 0;
        int right = width;
        int bottom = height;
        while (true) {
            int block = in.read();
            if (block == 0x3B || block == -1 && frames > 0) {
                break;
            }
            if (block == 0x21) {
                skip(in, 1);
                skipSubBlocks(in);
            } else if (block == 0x2C) {
                byte[] descriptor = exactly(in, 9);
                int w = MediaInfo.le16(descriptor, 4);
                int h = MediaInfo.le16(descriptor, 6);
                if (w == 0 || h == 0) {
                    return Optional.empty();
                }
                right = Math.max(right, MediaInfo.le16(descriptor, 0) + w);
                bottom = Math.max(bottom, MediaInfo.le16(descriptor, 2) + h);
                int local = descriptor[8] & 0xFF;
                if ((local & 0x80) != 0) {
                    skip(in, 3L << ((local & 7) + 1));
                }
                skip(in, 1);
                skipSubBlocks(in);
                if (++frames > MAX_FRAMES) {
                    return Optional.empty();
                }
            } else {
                return Optional.empty();
            }
        }
        return frames == 0 || width == 0 || height == 0 ? Optional.empty()
                : Optional.of(new Image("image/gif", right, bottom, frames > 1));
    }

    private static void skipSubBlocks(InputStream in) throws IOException {
        int length;
        while ((length = in.read()) > 0) {
            skip(in, length);
        }
        if (length < 0) {
            throw new EOFException();
        }
    }

    /* Every chunk is walked: the declared sizes must stay inside the file, a picture or animation frame must exist, and no
       frame may be larger than the canvas the app will draw. */
    private static Optional<Image> webp(InputStream in, long riffSize, long fileSize) throws IOException {
        long end = riffSize + 8;
        if (end > fileSize || fileSize - end > 1) {
            return Optional.empty();
        }
        long at = 12;
        int width = 0;
        int height = 0;
        boolean animated = false;
        boolean picture = false;
        boolean first = true;
        int frames = 0;
        while (at + 8 <= end) {
            byte[] header = exactly(in, 8);
            long length = le32(header, 4);
            long padded = length + (length & 1);
            if (at + 8 + length > end) {
                return Optional.empty();
            }
            long read = 0;
            if (first && ascii(header, 0, "VP8X") && length >= 10) {
                byte[] x = exactly(in, 10);
                read = 10;
                animated = (x[0] & 0x02) != 0;
                int[] canvas = MediaInfo.vp8xSize(x, 0);
                width = canvas[0];
                height = canvas[1];
            } else if (ascii(header, 0, "VP8 ") && length >= 10 || ascii(header, 0, "VP8L") && length >= 5) {
                boolean lossy = header[3] == ' ';
                byte[] data = exactly(in, lossy ? 10 : 5);
                read = data.length;
                int[] frame = lossy ? MediaInfo.vp8Size(data, 0) : MediaInfo.vp8lSize(data, 0);
                if (frame == null || frame[0] == 0 || frame[1] == 0 || width > 0 && (frame[0] > width || frame[1] > height)) {
                    return Optional.empty();
                }
                width = width == 0 ? frame[0] : width;
                height = height == 0 ? frame[1] : height;
                picture = true;
            } else if (ascii(header, 0, "ANMF") && length >= 16) {
                byte[] frame = exactly(in, 16);
                long frameWidth = 1L + MediaInfo.le24(frame, 6);
                long frameHeight = 1L + MediaInfo.le24(frame, 9);
                long right = 2L * MediaInfo.le24(frame, 0) + frameWidth;
                long bottom = 2L * MediaInfo.le24(frame, 3) + frameHeight;
                if (!animated || right > width || bottom > height || ++frames > MAX_FRAMES) {
                    return Optional.empty();
                }
                Optional<Long> walked = framePicture(in, length - 16, frameWidth, frameHeight);
                if (walked.isEmpty()) {
                    return Optional.empty();
                }
                read = 16 + walked.get();
                picture = true;
            }
            skip(in, Math.min(padded, end - at - 8) - read);
            at += 8 + padded;
            first = false;
        }
        return picture && width > 0 && height > 0 ? Optional.of(new Image("image/webp", width, height, animated)) : Optional.empty();
    }

    /* The chunks inside one animation frame, up to its picture, whose own header must say the size the frame declares: a
       decoder that believed the picture instead would allocate for it. Returns the bytes read, empty when it lies. */
    private static Optional<Long> framePicture(InputStream in, long length, long width, long height) throws IOException {
        long at = 0;
        while (at + 8 <= length) {
            byte[] header = exactly(in, 8);
            long size = le32(header, 4);
            if (at + 8 + size > length) {
                return Optional.empty();
            }
            boolean lossy = ascii(header, 0, "VP8 ");
            if (lossy || ascii(header, 0, "VP8L")) {
                int needed = lossy ? 10 : 5;
                if (size < needed) {
                    return Optional.empty();
                }
                byte[] data = exactly(in, needed);
                int[] picture = lossy ? MediaInfo.vp8Size(data, 0) : MediaInfo.vp8lSize(data, 0);
                return picture != null && picture[0] == width && picture[1] == height ? Optional.of(at + 8 + needed) : Optional.empty();
            }
            // Transparency and anything else that comes before the picture.
            long padded = Math.min(size + (size & 1), length - at - 8);
            skip(in, padded);
            at += 8 + padded;
        }
        return Optional.empty();
    }

    private static void skip(InputStream in, long count) throws IOException {
        if (count > 0) {
            in.skipNBytes(count);
        }
    }

    private static byte[] exactly(InputStream in, int count) throws IOException {
        byte[] bytes = in.readNBytes(count);
        if (bytes.length < count) {
            throw new EOFException();
        }
        return bytes;
    }

    private static boolean ascii(byte[] bytes, int offset, String expected) {
        for (int i = 0; i < expected.length(); i++) {
            if (bytes[offset + i] != expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static long le32(byte[] b, int offset) {
        return (MediaInfo.le24(b, offset) | (long) (b[offset + 3] & 0xFF) << 24) & 0xFFFFFFFFL;
    }

    public record Image(String type, int width, int height, boolean animated) {
    }
}
