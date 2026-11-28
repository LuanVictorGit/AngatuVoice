package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.CustomSoundService;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

/**
 * GET /api/sounds/{id}: the bytes of one sound the person brought, with the type its content showed.
 *
 * @author Angatu Sistemas
 */
public final class GetSoundRoute extends Route {

    public GetSoundRoute() {
        super("/api/sounds/{id}", RouteType.GET, GetSoundRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        CustomSoundService.Content sound = CustomSoundService.read(ctx.pathParam("id"))
                .orElseThrow(() -> new NotFoundResponse("Este som não existe mais."));
        ctx.contentType(sound.contentType()).result(sound.data());
    }
}
