package android.webkit;

public class WebSettings {
    public static final int LOAD_DEFAULT = -1;
    public static final int LOAD_NO_CACHE = 2;
    public static final int MIXED_CONTENT_ALWAYS_ALLOW = 0;

    WebSettings() {}

    public static String getDefaultUserAgent(android.content.Context context) { return System.getProperty("http.agent", "Mozilla/5.0"); }

    public void setJavaScriptEnabled(boolean yes) {}
    public boolean getJavaScriptEnabled() { return false; }
    public void setDomStorageEnabled(boolean yes) {}
    public boolean getDomStorageEnabled() { return false; }
    public void setDatabaseEnabled(boolean yes) {}
    public void setLoadWithOverviewMode(boolean yes) {}
    public boolean getLoadWithOverviewMode() { return false; }
    public void setUseWideViewPort(boolean yes) {}
    public boolean getUseWideViewPort() { return false; }
    public void setBlockNetworkImage(boolean yes) {}
    public boolean getBlockNetworkImage() { return false; }
    public void setLoadsImagesAutomatically(boolean yes) {}
    public void setMixedContentMode(int mode) {}
    public int getMixedContentMode() { return MIXED_CONTENT_ALWAYS_ALLOW; }
    public void setCacheMode(int mode) {}
    public void setUserAgentString(String agent) {}
    public String getUserAgentString() { return getDefaultUserAgent(null); }
}
