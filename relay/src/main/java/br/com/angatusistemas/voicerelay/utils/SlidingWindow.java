package br.com.angatusistemas.voicerelay.utils;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most so many events per key within a span of time. Keys with nothing recent are swept away, and when the map is full
 * of recent ones a new key is refused instead of growing it further.
 *
 * @author Angatu Sistemas
 */
public final class SlidingWindow {

    private static final int MAX_KEYS = 20_000;

    private final int max;
    private final long windowMs;
    private final Map<String, Deque<Long>> events = new ConcurrentHashMap<>();

    public SlidingWindow(int max, long windowMs) {
        this.max = max;
        this.windowMs = windowMs;
    }

    // True when another event would still fit; nothing is recorded.
    public boolean fits(String key) {
        boolean[] fits = {true};
        events.computeIfPresent(key, (k, times) -> {
            expire(times, System.currentTimeMillis());
            fits[0] = times.size() < max;
            return times.isEmpty() ? null : times;
        });
        return fits[0];
    }

    public void record(String key) {
        if (events.size() >= MAX_KEYS) {
            sweep();
        }
        events.compute(key, (k, times) -> {
            Deque<Long> list = times == null ? new ArrayDeque<>(4) : times;
            list.addLast(System.currentTimeMillis());
            while (list.size() > max) {
                list.pollFirst();
            }
            return list;
        });
    }

    // Records the event when it fits and says whether it did.
    public boolean take(String key) {
        if (events.size() >= MAX_KEYS) {
            sweep();
            if (events.size() >= MAX_KEYS && !events.containsKey(key)) {
                return false;
            }
        }
        long now = System.currentTimeMillis();
        boolean[] taken = new boolean[1];
        events.compute(key, (k, times) -> {
            Deque<Long> list = times == null ? new ArrayDeque<>(4) : times;
            expire(list, now);
            if (list.size() < max) {
                list.addLast(now);
                taken[0] = true;
            }
            return list;
        });
        return taken[0];
    }

    public void sweep() {
        long now = System.currentTimeMillis();
        events.keySet().forEach(key -> events.computeIfPresent(key, (k, times) -> {
            expire(times, now);
            return times.isEmpty() ? null : times;
        }));
    }

    private void expire(Deque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() > windowMs) {
            times.pollFirst();
        }
    }
}
