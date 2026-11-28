package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.connection.StatusCode;
import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.CustomSoundService;
import br.com.angatusistemas.voice.services.CustomSoundService.Kind;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * PUT /api/sounds/{id}: stores, or replaces, one audio file the person brought. The body is the file itself and the
 * headers carry its name, percent-encoded, and whether it is a notification or a call ringtone.
 *
 * @author Angatu Sistemas
 */
public final class UpdateSoundRoute extends Route {

    private static final long DISCARD_LIMIT = 64L * 1024 * 1024;
    private static final String INTERRUPTED = "O envio do arquivo foi interrompido.";

    public UpdateSoundRoute() {
        super("/api/sounds/{id}", RouteType.PUT, UpdateSoundRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        // The body comes first: refusing while the page is still sending leaves it with a broken connection and no reason.
        byte[] data = body(ctx);
        Kind kind = Kind.of(ctx.header("X-Sound-Kind"))
                .orElseThrow(() -> new BadRequestResponse("Tipo de som inválido."));
        String name = decode(ctx.header("X-Sound-Name"));
        CustomSoundService.Saved saved = CustomSoundService.store(ctx.pathParam("id"), name, kind, data);
        StatusCode status = saved.created() ? StatusCode.CREATED : StatusCode.OK;
        ctx.status(status.code()).contentType("application/json").result(GsonAPI.get().toJson(saved.sound()));
    }

    /* The whole upload, up to what the largest kind may weigh; anything beyond is read and thrown away before refusing. */
    private static byte[] body(Context ctx) {
        long length = ctx.req().getContentLengthLong();
        if (length <= 0) {
            throw new BadRequestResponse("Nenhum arquivo foi enviado.");
        }
        try (InputStream in = ctx.req().getInputStream()) {
            if (length > Kind.RING.maxBytes()) {
                // Past this much, reading it all costs more than the page missing the reason.
                if (length <= DISCARD_LIMIT) {
                    in.transferTo(OutputStream.nullOutputStream());
                }
                throw new BadRequestResponse(Kind.RING.tooBig());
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

    private static String decode(String header) {
        if (header == null) {
            return "";
        }
        try {
            return URLDecoder.decode(header, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse("O nome do som é inválido.");
        }
    }
}
