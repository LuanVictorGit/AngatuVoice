package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.AvatarService;
import br.com.angatusistemas.voice.utils.Ids;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

/**
 * GET /api/avatar/{id}: the stored profile picture of the local user or of a known participant.
 *
 * @author Angatu Sistemas
 */
public final class GetAvatarRoute extends Route {

    public GetAvatarRoute() {
        super("/api/avatar/{id}", RouteType.GET, GetAvatarRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        String id = ctx.pathParam("id");
        if (!Ids.matches(Ids.PERSON, id)) {
            throw new NotFoundResponse();
        }
        byte[] image = AvatarService.bytes(id).orElseThrow(NotFoundResponse::new);
        ctx.contentType("image/webp").result(image);
    }
}