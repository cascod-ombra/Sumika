package androidx.preference;

import android.content.Context;

public abstract class TwoStatePreference extends Preference {
    private boolean checked;
    private CharSequence summaryOn;
    private CharSequence summaryOff;

    TwoStatePreference(Context context) { super(context); }

    public boolean isChecked() { return checked; }

    public void setChecked(boolean yes) {
        checked = yes;
        keep((e, k) -> e.putBoolean(k, yes));
    }

    @Override
    void restore(Object v) { checked = v != null && (Boolean) v; }

    @Override
    public CharSequence getSummary() {
        CharSequence s = checked ? summaryOn : summaryOff;
        return s != null && s.length() > 0 ? s : super.getSummary();
    }

    public CharSequence getSummaryOn() { return summaryOn; }
    public void setSummaryOn(CharSequence s) { summaryOn = s; }
    public CharSequence getSummaryOff() { return summaryOff; }
    public void setSummaryOff(CharSequence s) { summaryOff = s; }
}
