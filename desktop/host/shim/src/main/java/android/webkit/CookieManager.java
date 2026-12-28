package android.webkit;

/** The cookies of the host, under the name extensions know. */
public abstract class CookieManager {
    private static volatile CookieManager instance;

    public static CookieManager getInstance() {
        if (instance == null) throw new IllegalStateException("no cookies yet");
        return instance;
    }

    /** Desktop only: called once by the host, before any extension is loaded. */
    public static synchronized void attach(CookieManager m) {
        if (instance != null) throw new IllegalStateException("already set");
        instance = m;
    }

    public abstract String getCookie(String url);

    public abstract void setCookie(String url, String value);

    public void setCookie(String url, String value, ValueCallback<Boolean> done) {
        setCookie(url, value);
        if (done != null) done.onReceiveValue(true);
    }

    public void setAcceptCookie(boolean yes) {}

    public void setAcceptThirdPartyCookies(WebView view, boolean yes) {}

    public void flush() {}
}
