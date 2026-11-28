package br.com.angatusistemas.voicerelay.routes;

import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voicerelay.entities.Media;
import br.com.angatusistemas.voicerelay.services.MediaStore;
import br.com.angatusistemas.voicerelay.services.NetHub;
import br.com.angatusistemas.voicerelay.services.Session;
import br.com.angatusistemas.voicerelay.services.Transfers;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * GET /api/media/{id}: a profile or space picture, streamed from disk to anyone connected.
 *
 * @author Angatu Sistemas
 */
public final class MediaRoute extends Route {

    public MediaRoute() {
        super("/api/media/{id}", RouteType.GET, MediaRoute::handle);
    }

    private static void handle(Context ctx) {
        Session session = NetHub.httpSession(ctx);
        Media media = MediaStore.find(ctx.pathParam("id"));
        if (media == null) {
            throw new NotFoundResponse("Imagem não encontrada.");
        }
        Path file = MediaStore.path(media.getId());
        Transfers.Slot slot = Transfers.take(session);
        boolean sending = false;
        try {
            long size = Files.size(file);
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("Cache-Control", "no-store");
            ctx.disableCompression();
            ctx.contentType(media.getType());
            ctx.header("Content-Length", Long.toString(size));
            ctx.result(slot.during(Files.newInputStream(file)));
            sending = true;
        } catch (NoSuchFileException e) {
            throw new NotFoundResponse("Imagem não encontrada.");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (!sending) {
                slot.close();
            }
        }
    }
}
