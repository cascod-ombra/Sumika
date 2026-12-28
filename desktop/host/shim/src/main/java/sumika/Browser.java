package sumika;

import java.util.Map;

/** The door from Android's WebView to the app, which has the real browser. The host puts itself behind it. */
public abstract class Browser {
    private static final StackWalker WHO = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static volatile Browser instance;

    /** Only for the classes beside this one: whoever has it speaks to the app. */
    public static Browser get() {
        if (WHO.getCallerClass().getClassLoader() != Browser.class.getClassLoader()) throw new SecurityException("sandbox: the way to the app");
        if (instance == null) throw new UnsupportedOperationException("There is no browser here.");
        return instance;
    }

    /** Called once by the host, before any extension is loaded. */
    public static synchronized void attach(Browser b) {
        if (instance != null) throw new IllegalStateException("already set");
        instance = b;
    }

    /** What happens in a page, in order. Called by the thread that reads from the app: never to be kept waiting. */
    public interface Events { void on(String event, Map<String, Object> what); }

    /** Opens a page for the extension that calls. Returns its number. */
    public abstract long open(Events to, Map<String, Object> how);

    public abstract void order(long page, String op, Map<String, Object> what);

    /** Brings the cookies of a page among those of the requests. */
    public abstract void sync(long page);

    /** The same for every page of the extension that calls. */
    public abstract void syncMine();

    /** The browser name of the requests. */
    public abstract String agent();
}
