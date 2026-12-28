package android.content;

import android.net.Uri;
import android.os.Bundle;

/** Holds its values and nothing else: there is no other app to send it to. */
public class Intent {
    public static final String ACTION_VIEW = "android.intent.action.VIEW";
    public static final String ACTION_SEARCH = "android.intent.action.SEARCH";
    public static final int FLAG_ACTIVITY_NEW_TASK = 0x10000000;

    private String action;
    private Uri data;
    private int flags;
    private final Bundle extras = new Bundle();

    public Intent() {}

    public Intent(String action) { this.action = action; }

    public Intent(String action, Uri data) { this.action = action; this.data = data; }

    public String getAction() { return action; }
    public Intent setAction(String action) { this.action = action; return this; }
    public Uri getData() { return data; }
    public String getDataString() { return data == null ? null : data.toString(); }
    public Intent setData(Uri data) { this.data = data; return this; }
    public Intent addFlags(int f) { flags |= f; return this; }
    public Intent setFlags(int f) { flags = f; return this; }
    public int getFlags() { return flags; }
    public Intent putExtra(String k, String v) { extras.putString(k, v); return this; }
    public Intent putExtra(String k, int v) { extras.putInt(k, v); return this; }
    public Intent putExtra(String k, boolean v) { extras.putBoolean(k, v); return this; }
    public String getStringExtra(String k) { return extras.getString(k); }
    public Bundle getExtras() { return extras; }
}
