package br.com.angatusistemas.voicerelay.utils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Streams an upload to a new file, never holding it in memory, and stops as soon as it passes the size allowed.
 *
 * @author Angatu Sistemas
 */
public final class Uploads {

    private static final int BUFFER = 32 * 1024;

    private Uploads() {
    }

    public static Received receive(InputStream body, Path target, long maxBytes) throws IOException {
        byte[] head = new byte[MediaInfo.HEAD_BYTES];
        int headLength = 0;
        long size = 0;
        try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = body.read(buffer)) > 0) {
                if (headLength < head.length) {
                    int copy = Math.min(read, head.length - headLength);
                    System.arraycopy(buffer, 0, head, headLength, copy);
                    headLength += copy;
                }
                size += read;
                if (size > maxBytes) {
                    return new Received(size, head, headLength, true);
                }
                out.write(buffer, 0, read);
            }
        }
        return new Received(size, head, headLength, false);
    }

    // The limit written the way people read it: "25 MB", "1,5 MB", "300 KB".
    public static String readableSize(long bytes) {
        if (bytes >= 1024 * 1024) {
            long tenths = bytes * 10 / (1024 * 1024);
            return tenths % 10 == 0 ? tenths / 10 + " MB" : tenths / 10 + "," + tenths % 10 + " MB";
        }
        return bytes >= 1024 ? bytes / 1024 + " KB" : bytes + " bytes";
    }

    public record Received(long size, byte[] head, int headLength, boolean tooLarge) {
    }
}
