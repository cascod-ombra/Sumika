package androidx.preference;

import android.content.Context;
import android.widget.EditText;

public class EditTextPreference extends DialogPreference {
    private String text;
    private OnBindEditTextListener onBind;

    public EditTextPreference(Context context) { super(context); }

    public String getText() { return text; }

    public void setText(String t) {
        text = t;
        keep((e, k) -> e.putString(k, t));
    }

    @Override
    void restore(Object v) { text = (String) v; }

    public OnBindEditTextListener getOnBindEditTextListener() { return onBind; }
    public void setOnBindEditTextListener(OnBindEditTextListener l) { onBind = l; }

    public interface OnBindEditTextListener { void onBindEditText(EditText editText); }
}
