package br.com.angatusistemas.voicerelay.routes;

import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voicerelay.entities.Media;
import br.com.angatusistemas.voicerelay.services.MediaStore;
import br.com.angatusistemas.voicerelay.services.NetHub;
import br.com.angatusistemas.voicerelay.services.Refusal;
import br.com.angatusistemas.voicerelay.services.Session;
import br.com.angatusistemas.voicerelay.services.Transfers;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import java.io.IOException;
import java.io.InputStream;

/**
 * POST /api/media: a profile or space picture (WebP or GIF) as the raw request body, its kind in X-AV-Kind. It waits for
 * a profile or a space to take it.
 *
 * @author Angatu Sistemas
 */
public final class MediaUploadRoute extends Route {

    public MediaUploadRoute() {
        super("/api/media", RouteType.POST, MediaUploadRoute::handle);
    }

    private static void handle(Context ctx) {
        Session session = NetHub.httpSession(ctx);
        String kind = ctx.header("X-AV-Kind");
        Media media;
        try (Transfers.Slot _ = Transfers.take(session); InputStream body = RawBody.of(ctx)) {
            media = MediaStore.upload(session, kind == null ? "" : kind, body, ctx.contentLength());
        } catch (Refusal refusal) {
            throw new HttpResponseException(refusal.status(), refusal.getMessage());
        } catch (IOException e) {
            throw new BadRequestResponse("O envio da imagem foi interrompido. Tente de novo.");
        }
        ctx.status(201).json(GsonAPI.get().toJson(new Uploaded(media.getId(), media.getType(), media.getSize(), media.getWidth(),
                media.getHeight(), media.isAnimated())));
    }

    private record Uploaded(String id, String type, long size, int width, int height, boolean animated) {
    }
}
