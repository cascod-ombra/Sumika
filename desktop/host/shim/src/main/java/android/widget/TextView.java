package android.widget;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.text.method.TransformationMethod;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/** Keeps its text and tells who watches it: extensions check in that way what is typed in their settings. */
public class TextView extends View {
    private static final int TYPE_MASK_VARIATION = 0xFF0;

    private final List<TextWatcher> watchers = new ArrayList<>();
    private CharSequence text = "";
    private CharSequence hint;
    private CharSequence error;
    private int inputType;
    private boolean hidden;

    public TextView(Context context) { super(context); }

    public CharSequence getText() { return text; }

    public final void setText(CharSequence t) {
        CharSequence old = text;
        String now = t == null ? "" : t.toString();
        for (TextWatcher w : List.copyOf(watchers)) w.beforeTextChanged(old, 0, old.length(), now.length());
        text = now;
        for (TextWatcher w : List.copyOf(watchers)) w.onTextChanged(now, 0, old.length(), now.length());
        for (TextWatcher w : List.copyOf(watchers)) w.afterTextChanged(new EditText.Text(now));
    }

    public CharSequence getHint() { return hint; }
    public final void setHint(CharSequence h) { hint = h; }
    public int getInputType() { return inputType; }
    public void setInputType(int type) { inputType = type; }

    /** Whether what is typed must not be read by who is near. */
    public boolean isSecret() {
        int variation = inputType & TYPE_MASK_VARIATION;
        int kind = inputType & 0xF;
        return hidden || kind == 1 && (variation == 0x80 || variation == 0xE0) || kind == 2 && variation == 0x10;
    }

    public void setHorizontallyScrolling(boolean yes) {}
    public void setSingleLine(boolean yes) {}
    public void addTextChangedListener(TextWatcher w) { watchers.add(w); }
    public void removeTextChangedListener(TextWatcher w) { watchers.remove(w); }
    public final void setTransformationMethod(TransformationMethod m) { hidden = m instanceof PasswordTransformationMethod; }
    public final int getCurrentTextColor() { return 0xFFFFFFFF; }
    public int getSelectionStart() { return 0; }
    public int getSelectionEnd() { return 0; }
    public CharSequence getError() { return error; }
    public void setError(CharSequence e) { error = e; }
}
