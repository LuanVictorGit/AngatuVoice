package br.com.angatusistemas.voicerelay.routes;

import io.javalin.http.Context;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;

/**
 * The raw body of an upload as a stream. The library's input filter reads small text bodies whole to scan them; then the
 * stream is spent and the copy it kept is used.
 *
 * @author Angatu Sistemas
 */
final class RawBody {

    private static final int SCANNED_BODY_BYTES = 64 * 1024;

    private RawBody() {
    }

    static InputStream of(Context ctx) throws IOException {
        PushbackInputStream stream = new PushbackInputStream(ctx.bodyInputStream(), 1);
        int first = stream.read();
        if (first == -1) {
            return ctx.contentLength() > 0 && ctx.contentLength() <= SCANNED_BODY_BYTES ? new ByteArrayInputStream(ctx.bodyAsBytes()) : stream;
        }
        stream.unread(first);
        return stream;
    }
}
