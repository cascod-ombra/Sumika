package android.text;

/** Text whose styles are accepted and not shown: pages made of text are drawn in one style. */
public class SpannableString implements Spannable {
    private final String text;

    public SpannableString(CharSequence text) { this.text = text.toString(); }

    @Override
    public void setSpan(Object what, int start, int end, int flags) {}

    @Override
    public void removeSpan(Object what) {}

    @Override
    public int length() { return text.length(); }

    @Override
    public char charAt(int i) { return text.charAt(i); }

    @Override
    public CharSequence subSequence(int start, int end) { return text.subSequence(start, end); }

    @Override
    public String toString() { return text; }
}
