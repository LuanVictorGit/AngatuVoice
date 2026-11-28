package br.com.angatusistemas.voicerelay.services;

import io.javalin.http.ServiceUnavailableResponse;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * How many files travel over HTTP at once. Each one holds a server thread for as long as the other side takes to send or
 * to read it, so a few threads are always left for everything else, and one address cannot take every place.
 *
 * @author Angatu Sistemas
 */
public final class Transfers {

    // The server runs 64 threads (see Main): what is left over keeps connections arriving and requests answered.
    private static final int MAX_RUNNING = 40;
    private static final int MAX_PER_ADDRESS = 24;
    private static final String BUSY = "O servidor está ocupado com outras transferências. Tente de novo em instantes.";
    private static final AtomicInteger RUNNING = new AtomicInteger();
    private static final Map<String, Integer> BY_ADDRESS = new ConcurrentHashMap<>();

    private Transfers() {
    }

    // A place for one transfer of this connection, or a 503 when there is none.
    public static Slot take(Session session) {
        String address = session.address();
        boolean[] taken = new boolean[1];
        BY_ADDRESS.compute(address, (key, count) -> {
            int running = count == null ? 0 : count;
            if (running >= MAX_PER_ADDRESS || RUNNING.get() >= MAX_RUNNING) {
                return count;
            }
            if (RUNNING.incrementAndGet() > MAX_RUNNING) {
                RUNNING.decrementAndGet();
                return count;
            }
            taken[0] = true;
            return running + 1;
        });
        if (!taken[0]) {
            throw new ServiceUnavailableResponse(BUSY);
        }
        return new Slot(address);
    }

    public static final class Slot implements AutoCloseable {

        private final String address;
        private final AtomicBoolean released = new AtomicBoolean();

        private Slot(String address) {
            this.address = address;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                BY_ADDRESS.computeIfPresent(address, (key, count) -> count <= 1 ? null : count - 1);
                RUNNING.decrementAndGet();
            }
        }

        // The body of a download: the place is given back when the server closes it, sent whole or not.
        public InputStream during(InputStream body) {
            return new FilterInputStream(body) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        Slot.this.close();
                    }
                }
            };
        }
    }
}
