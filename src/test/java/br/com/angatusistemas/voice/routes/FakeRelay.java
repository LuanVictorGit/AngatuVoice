package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.fail;

import br.com.angatusistemas.voice.utils.Crypto;
import com.google.gson.JsonObject;
import io.javalin.Javalin;
import io.javalin.websocket.WsContext;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A server on this computer that speaks just enough of the protocol for a test to decide, frame by frame, what the app
 * hears: for the cases a real server only produces by chance, and for a server older than spaces.
 *
 * @author Angatu Sistemas
 */
final class FakeRelay {

    static final String HTTP_TOKEN = "ab".repeat(32);

    private final List<JsonObject> received = new ArrayList<>();
    private final List<String> uploads = new ArrayList<>();
    private final Javalin server;
    private volatile WsContext app;
    private volatile String appId = "";
    // Given the app's id, the frames that answer its hello, the welcome included.
    private volatile Function<String, List<JsonObject>> greeting;
    // Given a request, its answer without the envelope, or null to say nothing, as an older server does.
    private volatile Function<JsonObject, JsonObject> answers = request -> null;

    FakeRelay() {
        server = Javalin.create(config -> {
            config.routes.ws("/ws/net", ws -> {
                ws.onConnect(ctx -> {
                    ctx.enableAutomaticPings(5, TimeUnit.SECONDS);
                    ctx.send("{\"t\":\"challenge\",\"n\":\"nonce\"}");
                });
                ws.onMessage(ctx -> receive(ctx, Page.json(ctx.message())));
            });
            config.routes.post("/api/media", ctx -> {
                synchronized (uploads) {
                    uploads.add(ctx.header("X-AV-Token") + " " + ctx.header("X-AV-Kind") + " " + ctx.bodyAsBytes().length);
                }
                if (ctx.bodyAsBytes()[0] != 'G') {
                    ctx.status(415).result("Use uma imagem WebP ou GIF válida.");
                } else {
                    ctx.status(201).result("{\"id\":\"" + "0".repeat(32) + "\",\"type\":\"image/gif\",\"animated\":true}");
                }
            });
            config.routes.get("/api/media/{id}", ctx -> {
                if (!HTTP_TOKEN.equals(ctx.header("X-AV-Token")) || !ctx.pathParam("id").startsWith("0")) {
                    ctx.status(404).result("Imagem não encontrada.");
                } else {
                    ctx.contentType("image/gif").result("GIF89a");
                }
            });
        }).start("127.0.0.1", 0);
    }

    String address() {
        return "ws://127.0.0.1:" + server.port();
    }

    void greet(Function<String, List<JsonObject>> frames) {
        greeting = frames;
    }

    void answer(Function<JsonObject, JsonObject> how) {
        answers = how;
    }

    void send(JsonObject frame) {
        app.send(frame.toString());
    }

    void send(String frame) {
        app.send(Page.json(frame).toString());
    }

    String appId() {
        return appId;
    }

    List<String> uploads() {
        synchronized (uploads) {
            return List.copyOf(uploads);
        }
    }

    // The first frame from the app, still unseen, that satisfies the condition; it is taken off the list.
    JsonObject await(String what, Predicate<JsonObject> wanted) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        synchronized (received) {
            while (true) {
                for (int i = 0; i < received.size(); i++) {
                    if (wanted.test(received.get(i))) {
                        return received.remove(i);
                    }
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    fail("the app never sent " + what);
                }
                received.wait(left);
            }
        }
    }

    boolean heard(Predicate<JsonObject> wanted) {
        synchronized (received) {
            return received.stream().anyMatch(wanted);
        }
    }

    private void receive(WsContext ctx, JsonObject frame) {
        String type = frame.get("t").getAsString();
        if ("hello".equals(type)) {
            app = ctx;
            appId = Crypto.fingerprint(Crypto.unb64(frame.get("pub").getAsString()));
            greeting.apply(appId).forEach(this::send);
        } else if ("ping".equals(type)) {
            JsonObject pong = new JsonObject();
            pong.addProperty("t", "pong");
            pong.add("n", frame.get("n"));
            ctx.send(pong.toString());
        } else if (frame.has("r")) {
            JsonObject answer = answers.apply(frame.deepCopy());
            if (answer != null) {
                answer.addProperty("t", "res");
                answer.add("r", frame.get("r"));
                if (!answer.has("ok")) {
                    answer.addProperty("ok", true);
                }
                ctx.send(answer.toString());
            }
        }
        synchronized (received) {
            received.add(frame);
            received.notifyAll();
        }
    }
}
