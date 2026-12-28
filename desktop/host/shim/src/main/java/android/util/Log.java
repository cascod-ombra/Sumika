package android.util;

/** Logs go to stderr: stdout is the host's protocol channel. */
public final class Log {
    private Log() {}

    private static int print(String level, String tag, String msg, Throwable tr) {
        System.err.println("[" + level + "/" + tag + "] " + msg);
        if (tr != null) tr.printStackTrace(System.err);
        return 0;
    }

    public static final int VERBOSE = 2;
    public static final int DEBUG = 3;
    public static final int INFO = 4;
    public static final int WARN = 5;
    public static final int ERROR = 6;
    public static final int ASSERT = 7;

    public static int println(int priority, String tag, String msg) {
        return print(priority >= VERBOSE && priority <= ASSERT ? "VDIWEA".substring(priority - 2, priority - 1) : "?", tag, msg, null);
    }

    public static int wtf(String tag, String msg) { return print("A", tag, msg, null); }
    public static int wtf(String tag, String msg, Throwable tr) { return print("A", tag, msg, tr); }
    public static String getStackTraceString(Throwable tr) {
        if (tr == null) return "";
        java.io.StringWriter out = new java.io.StringWriter();
        tr.printStackTrace(new java.io.PrintWriter(out, true));
        return out.toString();
    }
    public static int v(String tag, String msg) { return print("V", tag, msg, null); }
    public static int v(String tag, String msg, Throwable tr) { return print("V", tag, msg, tr); }
    public static int d(String tag, String msg) { return print("D", tag, msg, null); }
    public static int d(String tag, String msg, Throwable tr) { return print("D", tag, msg, tr); }
    public static int i(String tag, String msg) { return print("I", tag, msg, null); }
    public static int i(String tag, String msg, Throwable tr) { return print("I", tag, msg, tr); }
    public static int w(String tag, String msg) { return print("W", tag, msg, null); }
    public static int w(String tag, String msg, Throwable tr) { return print("W", tag, msg, tr); }
    public static int w(String tag, Throwable tr) { return print("W", tag, "", tr); }
    public static int e(String tag, String msg) { return print("E", tag, msg, null); }
    public static int e(String tag, String msg, Throwable tr) { return print("E", tag, msg, tr); }
    public static boolean isLoggable(String tag, int level) { return true; }
}
