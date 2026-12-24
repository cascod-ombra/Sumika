package android.os;

import java.util.concurrent.ScheduledThreadPoolExecutor;

/** The "main thread" extensions post work to: one thread, started when first used. */
public final class Looper {
    private static final Looper MAIN = new Looper();

    private volatile Thread thread;
    final ScheduledThreadPoolExecutor queue = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "main-looper");
        t.setDaemon(true);
        thread = t;
        return t;
    });

    private Looper() { queue.setRemoveOnCancelPolicy(true); }

    public static Looper getMainLooper() { return MAIN; }

    /** The looper of this thread, or null: only the main one has it. */
    public static Looper myLooper() { return MAIN.isCurrentThread() ? MAIN : null; }

    public boolean isCurrentThread() { return Thread.currentThread() == thread; }

    public Thread getThread() { return thread; }

    public static void prepare() {}

    public static void loop() {}
}
