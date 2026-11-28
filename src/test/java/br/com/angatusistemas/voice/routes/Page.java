package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.fail;

import br.com.angatusistemas.lib.gson.GsonAPI;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * What the interface of one app sees, for tests: its signed-in requests and everything its live channel receives.
 *
 * @author Angatu Sistemas
 */
final class Page {

    private static final long WAIT_MS = 15_000;

    private final TestServer app;
    private final List<JsonObject> events = new ArrayList<>();

    private Page(TestServer app) {
        this.app = app;
    }

    static Page open(TestServer app) throws Exception {
        Page page = new Page(app);
        TestServer.HTTP.newWebSocketBuilder().header("Cookie", app.cookie())
                .buildAsync(URI.create("ws://127.0.0.1:" + app.port() + "/ws"), page.new Listener()).get(10, TimeUnit.SECONDS);
        page.await("open", data -> true);
        return page;
    }

    JsonObject state() throws Exception {
        return json(app.get("/api/state").body());
    }

    TestServer app() {
        return app;
    }

    static JsonObject json(String text) {
        return GsonAPI.get().fromJson(text, JsonObject.class);
    }

    // The first event of this name, still unseen, that satisfies the condition; it is taken off the list.
    JsonObject await(String name, Predicate<JsonObject> wanted) throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        synchronized (events) {
            while (true) {
                for (int i = 0; i < events.size(); i++) {
                    JsonObject event = events.get(i);
                    if (event.get("e").getAsString().equals(name) && wanted.test(event.getAsJsonObject("d"))) {
                        events.remove(i);
                        return event.getAsJsonObject("d");
                    }
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    fail("no event " + name + "; unseen: " + events.stream().map(e -> e.get("e").getAsString()).toList());
                }
                events.wait(left);
            }
        }
    }

    boolean saw(String name) {
        synchronized (events) {
            return events.stream().anyMatch(event -> event.get("e").getAsString().equals(name));
        }
    }

    void forgetEvents() {
        synchronized (events) {
            events.clear();
        }
    }

    static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                fail("never happened: " + what);
            }
            Thread.sleep(50);
        }
    }

    // Reads the state until it satisfies the condition, and returns that reading.
    JsonObject stateWhen(String what, Predicate<JsonObject> condition) throws Exception {
        JsonObject[] last = new JsonObject[1];
        Supplier<JsonObject> read = () -> {
            try {
                return state();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        until(what, () -> condition.test(last[0] = read.get()));
        return last[0];
    }

    private final class Listener implements WebSocket.Listener {

        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                JsonObject event = json(partial.toString());
                partial.setLength(0);
                synchronized (events) {
                    events.add(event);
                    events.notifyAll();
                }
            }
            socket.request(1);
            return null;
        }
    }
}
