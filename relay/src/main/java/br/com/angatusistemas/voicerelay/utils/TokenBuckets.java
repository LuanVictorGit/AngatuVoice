package br.com.angatusistemas.voicerelay.utils;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A token bucket per key: a burst is fine, a script repeating the same thing is not. Buckets that filled up again are the
 * same as no bucket at all and are dropped, so the map only holds who has been busy lately.
 *
 * @author Angatu Sistemas
 */
public final class TokenBuckets {

    private static final int MAX_KEYS = 10_000;

    private final double burst;
    private final double perSecond;
    private final Map<String, double[]> buckets = new ConcurrentHashMap<>();

    public TokenBuckets(double burst, double perSecond) {
        this.burst = burst;
        this.perSecond = perSecond;
    }

    public boolean take(String key) {
        long now = System.nanoTime();
        if (buckets.size() >= MAX_KEYS) {
            sweep();
        }
        boolean[] allowed = new boolean[1];
        buckets.compute(key, (k, bucket) -> {
            double[] b = bucket == null ? new double[]{burst, now} : bucket;
            b[0] = Math.min(burst, b[0] + (now - (long) b[1]) / 1e9 * perSecond);
            b[1] = now;
            if (b[0] >= 1) {
                b[0] -= 1;
                allowed[0] = true;
            }
            return b;
        });
        return allowed[0];
    }

    public void sweep() {
        long now = System.nanoTime();
        buckets.keySet().forEach(key -> buckets.computeIfPresent(key,
                (k, b) -> b[0] + (now - (long) b[1]) / 1e9 * perSecond >= burst ? null : b));
    }
}
