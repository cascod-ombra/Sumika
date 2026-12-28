package android.os;

import java.util.Locale;

public final class LocaleList {
    private final Locale[] list;

    public LocaleList(Locale... list) {
        this.list = list;
    }

    public static LocaleList getDefault() {
        return new LocaleList(Locale.getDefault());
    }

    public static LocaleList getAdjustedDefault() {
        return getDefault();
    }

    public Locale get(int index) {
        return index >= 0 && index < list.length ? list[index] : null;
    }

    public int size() {
        return list.length;
    }

    public boolean isEmpty() {
        return list.length == 0;
    }

    public String toLanguageTags() {
        StringBuilder sb = new StringBuilder();
        for (Locale l : list) {
            if (sb.length() > 0) sb.append(',');
            sb.append(l.toLanguageTag());
        }
        return sb.toString();
    }
}
