package android.text;

public class TextUtils {
    public static boolean isEmpty(CharSequence s) { return s == null || s.length() == 0; }

    public static boolean isDigitsOnly(CharSequence s) { return s.chars().allMatch(Character::isDigit); }

    public static boolean equals(CharSequence a, CharSequence b) {
        return a == b || a != null && b != null && a.toString().contentEquals(b);
    }

    public static String join(CharSequence between, Iterable<?> parts) {
        StringBuilder out = new StringBuilder();
        for (Object p : parts) {
            if (out.length() > 0) out.append(between);
            out.append(p);
        }
        return out.toString();
    }

    public static String join(CharSequence between, Object[] parts) { return join(between, java.util.Arrays.asList(parts)); }
}
