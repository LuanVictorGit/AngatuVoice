package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.PeerNetwork;
import br.com.angatusistemas.voice.services.ServerInfo;
import br.com.angatusistemas.voice.utils.Ids;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

/**
 * GET /api/media/{id}: a profile or space picture from the server, streamed through. What an id holds never changes.
 *
 * @author Angatu Sistemas
 */
public final class GetMediaRoute extends Route {

    public GetMediaRoute() {
        super("/api/media/{id}", RouteType.GET, GetMediaRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        String id = ctx.pathParam("id");
        if (!Ids.matches(Ids.MEDIA, id) || PeerNetwork.connected() && !ServerInfo.modern()) {
            throw new NotFoundResponse("Arquivo indisponível.");
        }
        ServerCall.stream(ctx, "/api/media/" + id);
    }
}
