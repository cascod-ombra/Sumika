package android.os;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class Handler {
    private final Looper looper;
    private final Map<Future<?>, Runnable> waiting = new ConcurrentHashMap<>();

    public Handler() { this(Looper.getMainLooper()); }

    public Handler(Looper looper) { this.looper = looper; }

    public final Looper getLooper() { return looper; }

    public final boolean post(Runnable r) { return postDelayed(r, 0); }

    public final boolean postDelayed(Runnable r, long delay) {
        waiting.keySet().removeIf(Future::isDone);
        Future<?> f = looper.queue.schedule(() -> {
            try {
                r.run();
            } catch (Throwable e) {
                // Android would close the app: here only this piece of work ends.
                e.printStackTrace(System.err);
            }
        }, Math.max(0, delay), TimeUnit.MILLISECONDS);
        waiting.put(f, r);
        return true;
    }

    public final void removeCallbacks(Runnable r) {
        waiting.forEach((f, x) -> { if (x == r) f.cancel(false); });
        waiting.values().removeIf(x -> x == r);
    }

    public final void removeCallbacksAndMessages(Object token) {
        waiting.keySet().forEach(f -> f.cancel(false));
        waiting.clear();
    }
}
