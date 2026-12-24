package android.webkit;

public class WebSettings {
    public static final int LOAD_DEFAULT = -1;
    public static final int LOAD_NORMAL = 0;
    public static final int LOAD_CACHE_ELSE_NETWORK = 1;
    public static final int LOAD_NO_CACHE = 2;
    public static final int LOAD_CACHE_ONLY = 3;
    public static final int MIXED_CONTENT_ALWAYS_ALLOW = 0;
    public static final int MIXED_CONTENT_NEVER_ALLOW = 1;
    public static final int MIXED_CONTENT_COMPATIBILITY_MODE = 2;

    private final Runnable changed;
    private volatile boolean script;
    private volatile boolean storage;
    private volatile boolean wide;
    private volatile boolean overview;
    private volatile boolean noImages;
    private volatile boolean images = true;
    private volatile int mixed = MIXED_CONTENT_NEVER_ALLOW;
    private volatile int cache = LOAD_DEFAULT;
    private volatile String agent;

    WebSettings(Runnable changed) { this.changed = changed; }

    public static String getDefaultUserAgent(android.content.Context context) { return sumika.Browser.get().agent(); }

    public void setJavaScriptEnabled(boolean yes) { script = yes; changed.run(); }
    public boolean getJavaScriptEnabled() { return script; }
    public void setBlockNetworkImage(boolean yes) { noImages = yes; changed.run(); }
    public boolean getBlockNetworkImage() { return noImages; }
    public void setLoadsImagesAutomatically(boolean yes) { images = yes; changed.run(); }
    public boolean getLoadsImagesAutomatically() { return images; }
    public void setUserAgentString(String name) { agent = name == null || name.isBlank() ? null : name; changed.run(); }
    public String getUserAgentString() { return agent == null ? getDefaultUserAgent(null) : agent; }

    // Kept but without effect: pages always have storage, and the rest is about how they look.
    public void setDomStorageEnabled(boolean yes) { storage = yes; }
    public boolean getDomStorageEnabled() { return storage; }
    public void setDatabaseEnabled(boolean yes) {}
    public void setLoadWithOverviewMode(boolean yes) { overview = yes; }
    public boolean getLoadWithOverviewMode() { return overview; }
    public void setUseWideViewPort(boolean yes) { wide = yes; }
    public boolean getUseWideViewPort() { return wide; }
    public void setMixedContentMode(int mode) { mixed = mode; }
    public int getMixedContentMode() { return mixed; }
    public void setCacheMode(int mode) { cache = mode; }
    public int getCacheMode() { return cache; }
    public void setMediaPlaybackRequiresUserGesture(boolean yes) {}
    public void setJavaScriptCanOpenWindowsAutomatically(boolean yes) {}
    public void setSupportMultipleWindows(boolean yes) {}
    public void setSupportZoom(boolean yes) {}
    public void setBuiltInZoomControls(boolean yes) {}
    public void setDisplayZoomControls(boolean yes) {}
    // Pages cannot reach files, whatever is asked here.
    public void setAllowFileAccess(boolean yes) {}
    public void setAllowContentAccess(boolean yes) {}
}
