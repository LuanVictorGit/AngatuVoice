package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.entities.CustomSound;
import br.com.angatusistemas.voice.services.CustomSoundService;
import br.com.angatusistemas.voice.services.CustomSoundService.Kind;
import io.javalin.http.Context;
import java.util.List;

/**
 * GET /api/sounds: the sounds the person brought, oldest first, and the limits an upload has to respect.
 *
 * @author Angatu Sistemas
 */
public final class ListSoundsRoute extends Route {

    public ListSoundsRoute() {
        super("/api/sounds", RouteType.GET, ListSoundsRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        Limits limits = new Limits(CustomSoundService.MAX_FILES, Limit.of(Kind.ALERT), Limit.of(Kind.RING));
        ctx.contentType("application/json").result(GsonAPI.get().toJson(new Listing(CustomSoundService.list(), limits)));
    }

    private record Listing(List<CustomSound> sounds, Limits limits) {
    }

    private record Limits(int files, Limit alert, Limit ring) {
    }

    private record Limit(long bytes, int seconds) {

        static Limit of(Kind kind) {
            return new Limit(kind.maxBytes(), kind.maxSeconds());
        }
    }
}
