package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.connection.StatusCode;
import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.MediaService;
import br.com.angatusistemas.voice.services.MediaService.Kind;
import com.google.gson.JsonObject;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * POST /api/media: a profile or space picture, the file itself as the body and its kind in X-Media-Kind, on to the server.
 *
 * @author Angatu Sistemas
 */
public final class UploadMediaRoute extends Route {

    private static final long DISCARD_LIMIT = 64L * 1024 * 1024;
    private static final String INTERRUPTED = "O envio da imagem foi interrompido.";

    public UploadMediaRoute() {
        super("/api/media", RouteType.POST, UploadMediaRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        // The body comes first: refusing while the page is still sending leaves it with a broken connection and no reason.
        byte[] data = body(ctx);
        Kind kind = Kind.of(ctx.header("X-Media-Kind"))
                .orElseThrow(() -> new BadRequestResponse("Tipo de imagem inválido."));
        if (data.length > kind.maxBytes()) {
            throw tooLarge(kind);
        }
        JsonObject stored = ServerCall.ask(() -> MediaService.upload(kind, data));
        ctx.status(StatusCode.CREATED.code()).contentType("application/json").result(stored.toString());
    }

    /* The whole upload, up to what the largest kind may weigh; anything beyond is read and thrown away before refusing. */
    private static byte[] body(Context ctx) {
        long length = ctx.req().getContentLengthLong();
        if (length <= 0) {
            throw new BadRequestResponse("Nenhum arquivo foi enviado.");
        }
        try (InputStream in = ctx.req().getInputStream()) {
            if (length > Kind.largestBytes()) {
                if (length <= DISCARD_LIMIT) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                throw tooLarge(Kind.of(ctx.header("X-Media-Kind")).orElse(Kind.BANNER));
            }
            byte[] data = in.readNBytes((int) length);
            if (data.length != length) {
                throw new BadRequestResponse(INTERRUPTED);
            }
            return data;
        } catch (IOException e) {
            throw new BadRequestResponse(INTERRUPTED);
        }
    }

    private static HttpResponseException tooLarge(Kind kind) {
        return new HttpResponseException(StatusCode.PAYLOAD_TOO_LARGE.code(), kind.tooLarge());
    }
}
