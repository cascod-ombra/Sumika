package android.graphics;

import java.awt.Font;
import java.io.File;

public class Typeface {
    public static final int NORMAL = 0;
    public static final int BOLD = 1;
    public static final int ITALIC = 2;
    public static final int BOLD_ITALIC = 3;

    public static final Typeface DEFAULT = new Typeface(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
    public static final Typeface DEFAULT_BOLD = new Typeface(new Font(Font.SANS_SERIF, Font.BOLD, 12));
    public static final Typeface SANS_SERIF = DEFAULT;
    public static final Typeface SERIF = new Typeface(new Font(Font.SERIF, Font.PLAIN, 12));
    public static final Typeface MONOSPACE = new Typeface(new Font(Font.MONOSPACED, Font.PLAIN, 12));

    final Font font;

    private Typeface(Font font) { this.font = font; }

    public static Typeface createFromFile(File file) {
        try {
            return new Typeface(Font.createFont(Font.TRUETYPE_FONT, file));
        } catch (Exception e) {
            throw new RuntimeException("Font not usable: " + file.getName(), e);
        }
    }

    public static Typeface createFromFile(String path) { return createFromFile(new File(path)); }

    /** The styles have the same numbers in Java. */
    public static Typeface create(Typeface family, int style) {
        return new Typeface((family == null ? DEFAULT : family).font.deriveFont(style));
    }

    public static Typeface create(String family, int style) { return create(DEFAULT, style); }
}
