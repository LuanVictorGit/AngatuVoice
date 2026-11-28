package br.com.angatusistemas.voice.routes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import br.com.angatusistemas.lib.gson.GsonAPI;
import br.com.angatusistemas.voice.services.LiveHub;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The live channel against the real server: the session gate and the window's state, on connecting and on each change.
 *
 * @author Angatu Sistemas
 */
class LiveRouteTest {

    private static TestServer server;

    @BeforeAll
    static void boot() throws Exception {
        server = TestServer.start();
    }

    @Test
    void aSocketWithoutASessionIsClosed() throws Exception {
        CompletableFuture<Integer> closed = new CompletableFuture<>();
        TestServer.HTTP.newWebSocketBuilder().buildAsync(socket(), new WebSocket.Listener() {
            @Override
            public CompletionStage<?> onClose(WebSocket webSocket, int status, String reason) {
                closed.complete(status);
                return null;
            }
        }).get(10, TimeUnit.SECONDS);
        assertEquals(LiveHub.SESSION_EXPIRED, closed.get(10, TimeUnit.SECONDS));
    }

    @Test
    void thePageLearnsWhetherItsWindowIsOnScreen() throws Exception {
        LiveHub.windowHidden(false);
        BlockingQueue<Boolean> first = new LinkedBlockingQueue<>();
        WebSocket page = connect(first);
        assertEquals(Boolean.FALSE, first.poll(10, TimeUnit.SECONDS));

        LiveHub.windowHidden(true);
        assertEquals(Boolean.TRUE, first.poll(10, TimeUnit.SECONDS));
        // The same state again is not news.
        LiveHub.windowHidden(true);
        assertNull(first.poll(500, TimeUnit.MILLISECONDS));

        BlockingQueue<Boolean> second = new LinkedBlockingQueue<>();
        WebSocket reloaded = connect(second);
        assertEquals(Boolean.TRUE, second.poll(10, TimeUnit.SECONDS));

        // However fast it changes, the last message is the state the window ended in.
        for (int i = 0; i < 200; i++) {
            LiveHub.windowHidden(i % 2 == 0);
        }
        Boolean last = null;
        for (Boolean next = second.poll(2, TimeUnit.SECONDS); next != null; next = second.poll(500, TimeUnit.MILLISECONDS)) {
            last = next;
        }
        assertNotNull(last);
        assertEquals(Boolean.FALSE, last);
        page.abort();
        reloaded.abort();
    }

    private static URI socket() {
        return URI.create("ws://127.0.0.1:" + server.port() + "/ws");
    }

    /* Collects the window.state messages of one signed-in connection. */
    private static WebSocket connect(BlockingQueue<Boolean> states) throws Exception {
        return TestServer.HTTP.newWebSocketBuilder().header("Cookie", server.cookie()).buildAsync(socket(), new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    JsonObject message = GsonAPI.get().fromJson(text.toString(), JsonObject.class);
                    text.setLength(0);
                    if ("window.state".equals(message.get("e").getAsString())) {
                        states.add(message.getAsJsonObject("d").get("hidden").getAsBoolean());
                    }
                }
                webSocket.request(1);
                return null;
            }
        }).get(10, TimeUnit.SECONDS);
    }
}
