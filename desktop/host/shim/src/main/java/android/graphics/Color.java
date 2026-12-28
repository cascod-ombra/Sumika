package android.graphics;

import java.util.Locale;
import java.util.Map;

public class Color {
    public static final int BLACK = 0xFF000000;
    public static final int DKGRAY = 0xFF444444;
    public static final int GRAY = 0xFF888888;
    public static final int LTGRAY = 0xFFCCCCCC;
    public static final int WHITE = 0xFFFFFFFF;
    public static final int RED = 0xFFFF0000;
    public static final int GREEN = 0xFF00FF00;
    public static final int BLUE = 0xFF0000FF;
    public static final int YELLOW = 0xFFFFFF00;
    public static final int CYAN = 0xFF00FFFF;
    public static final int MAGENTA = 0xFFFF00FF;
    public static final int TRANSPARENT = 0;

    private static final Map<String, Integer> NAMES = Map.of("black", BLACK, "gray", GRAY, "white", WHITE, "red", RED,
        "green", GREEN, "blue", BLUE, "yellow", YELLOW, "cyan", CYAN, "magenta", MAGENTA);

    public static int alpha(int c) { return c >>> 24; }
    public static int red(int c) { return (c >> 16) & 0xFF; }
    public static int green(int c) { return (c >> 8) & 0xFF; }
    public static int blue(int c) { return c & 0xFF; }
    public static int rgb(int r, int g, int b) { return argb(255, r, g, b); }
    public static int argb(int a, int r, int g, int b) { return a << 24 | r << 16 | g << 8 | b; }

    /** "#RRGGBB", "#AARRGGBB" or a name. */
    public static int parseColor(String s) {
        if (s.startsWith("#") && (s.length() == 7 || s.length() == 9)) {
            long c = Long.parseLong(s.substring(1), 16);
            return (int) (s.length() == 7 ? c | 0xFF000000L : c);
        }
        Integer named = NAMES.get(s.toLowerCase(Locale.ROOT));
        if (named == null) throw new IllegalArgumentException("Unknown color");
        return named;
    }
}
