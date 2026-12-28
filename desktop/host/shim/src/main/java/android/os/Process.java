package android.os;

import java.lang.management.ManagementFactory;

public class Process {
    /** When this process started, on the clock of SystemClock.elapsedRealtime. */
    public static long getStartElapsedRealtime() {
        return SystemClock.elapsedRealtime() - ManagementFactory.getRuntimeMXBean().getUptime();
    }

    public static int myPid() { return 1; }
}
