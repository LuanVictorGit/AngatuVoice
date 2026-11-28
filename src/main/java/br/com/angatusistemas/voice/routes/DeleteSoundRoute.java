package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.CustomSoundService;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;
import java.util.Map;

/**
 * DELETE /api/sounds/{id}: removes one sound the person brought and answers the sound choices left, in which every event
 * that used it plays the default again.
 *
 * @author Angatu Sistemas
 */
public final class DeleteSoundRoute extends Route {

    public DeleteSoundRoute() {
        super("/api/sounds/{id}", RouteType.DELETE, DeleteSoundRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        String events = CustomSoundService.remove(ctx.pathParam("id"))
                .orElseThrow(() -> new NotFoundResponse("Este som não existe mais."));
        ctx.contentType("application/json").result(GsonAPI.get().toJson(Map.of("events", events)));
    }
}
