package android.widget;

import android.content.Context;
import android.text.Editable;
import android.view.View;

public class EditText extends TextView {
    private static final int BUTTON_OK = 16908313; // android.R.id.button1

    /** The "OK" of the window it is in: extensions turn it off while the text is not valid. */
    private final Button ok;
    private final View root;

    public EditText(Context context) {
        super(context);
        ok = new Button(context);
        root = new View(context) {
            @Override
            @SuppressWarnings("unchecked")
            public <T extends View> T findViewById(int id) { return id == BUTTON_OK ? (T) ok : null; }
        };
    }

    @Override
    public View getRootView() { return root; }

    public boolean isAccepted() { return ok.isEnabled() && (getError() == null || getError().length() == 0); }

    @Override
    public Editable getText() { return new Text(super.getText()); }

    public void selectAll() {}
    public void setSelection(int at) {}
    public void setSelection(int start, int end) {}

    static final class Text implements Editable {
        private final StringBuilder s;

        Text(CharSequence t) { s = new StringBuilder(t); }

        @Override public int length() { return s.length(); }
        @Override public char charAt(int i) { return s.charAt(i); }
        @Override public CharSequence subSequence(int a, int b) { return s.subSequence(a, b); }
        @Override public String toString() { return s.toString(); }
        @Override public Appendable append(CharSequence c) { s.append(c); return this; }
        @Override public Appendable append(CharSequence c, int a, int b) { s.append(c, a, b); return this; }
        @Override public Appendable append(char c) { s.append(c); return this; }
        @Override public void setSpan(Object what, int start, int end, int flags) {}
        @Override public void removeSpan(Object what) {}
    }
}
