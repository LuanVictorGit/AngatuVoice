package br.com.angatusistemas.voice.routes;

import br.com.angatusistemas.lib.javalin.routes.Route;
import br.com.angatusistemas.lib.javalin.routes.RouteType;
import br.com.angatusistemas.voice.services.NetBridge;
import com.google.gson.JsonObject;
import io.javalin.http.BadRequestResponse;
import io.javalin.http.Context;
import io.javalin.http.NotFoundResponse;

/**
 * POST /api/net/{type}: one request about spaces, profiles, search, reports or the administrator's panel, passed on to
 * the server from a closed list.
 *
 * @author Angatu Sistemas
 */
public final class NetRoute extends Route {

    private static final int MAX_BODY = 64 * 1024;
    private static final String INVALID = "Pedido inválido.";

    public NetRoute() {
        super("/api/net/{type}", RouteType.POST, NetRoute::handle);
    }

    private static void handle(Context ctx) {
        Guard.requireSession(ctx);
        String type = ctx.pathParam("type");
        if (!NetBridge.known(type)) {
            throw new NotFoundResponse("Pedido desconhecido.");
        }
        String text = ctx.body();
        if (text.length() > MAX_BODY) {
            throw new BadRequestResponse(INVALID);
        }
        JsonObject body = text.isBlank() ? new JsonObject() : JsonBody.read(ctx, JsonObject.class);
        JsonObject frame;
        try {
            frame = NetBridge.frame(type, body);
        } catch (IllegalArgumentException e) {
            throw new BadRequestResponse(INVALID);
        }
        // The content type is set only once there is an answer: a refusal then goes out as plain text.
        JsonObject answer = ServerCall.ask(() -> NetBridge.forward(frame));
        ctx.contentType("application/json").result(answer.toString());
    }
}
