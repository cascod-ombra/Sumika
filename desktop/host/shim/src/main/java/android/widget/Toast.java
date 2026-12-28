package android.widget;

import android.content.Context;
import java.util.function.Consumer;

/** A short message: whoever waits on this thread gets it, otherwise the log of the host. */
public class Toast {
    public static final int LENGTH_SHORT = 0;
    public static final int LENGTH_LONG = 1;

    private static final ThreadLocal<Consumer<String>> LISTENER = new ThreadLocal<>();

    private final CharSequence text;

    private Toast(CharSequence text) { this.text = text; }

    public static Toast makeText(Context context, CharSequence text, int duration) { return new Toast(text); }

    /** Desktop only: hands over the messages of this thread, until it gets null. */
    public static void listen(Consumer<String> to) {
        if (to == null) LISTENER.remove();
        else LISTENER.set(to);
    }

    public void show() {
        Consumer<String> to = LISTENER.get();
        if (to != null) to.accept(String.valueOf(text));
        else System.err.println("[toast] " + text);
    }

    public void cancel() {}
}
