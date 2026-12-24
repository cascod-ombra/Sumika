package android.content.res;

import java.util.Locale;

public final class Configuration {
    public static final int UI_MODE_NIGHT_MASK = 0x30;
    public static final int UI_MODE_NIGHT_NO = 0x10;
    public static final int UI_MODE_NIGHT_YES = 0x20;

    public int uiMode = UI_MODE_NIGHT_YES;
    public Locale locale = Locale.getDefault();
}
