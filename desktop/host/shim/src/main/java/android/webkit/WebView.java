package android.webkit;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.view.ViewGroup;
import java.util.Map;

/** The browser inside an app. The desktop has none for extensions yet, and says so when one is made. */
public class WebView extends ViewGroup {
    public WebView(Context context) {
        super(context);
        throw new UnsupportedOperationException("This source needs a browser inside the app, which does not work on Windows yet.");
    }

    public static PackageInfo getCurrentWebViewPackage() { return null; }
    public static ClassLoader getWebViewClassLoader() { return WebView.class.getClassLoader(); }
    public static void setWebContentsDebuggingEnabled(boolean yes) {}
    public WebSettings getSettings() { return new WebSettings(); }
    public void setWebViewClient(WebViewClient client) {}
    public void setWebChromeClient(WebChromeClient client) {}
    public void addJavascriptInterface(Object object, String name) {}
    public void removeJavascriptInterface(String name) {}
    public void loadUrl(String url) {}
    public void loadUrl(String url, Map<String, String> headers) {}
    public void postUrl(String url, byte[] data) {}
    public void loadData(String data, String mimeType, String encoding) {}
    public void loadDataWithBaseURL(String base, String data, String mimeType, String encoding, String history) {}
    public void evaluateJavascript(String script, ValueCallback<String> result) {}
    public String getUrl() { return null; }
    public String getTitle() { return null; }
    public void stopLoading() {}
    public void reload() {}
    public void clearCache(boolean files) {}
    public void clearHistory() {}
    public void onPause() {}
    public void onResume() {}
    public void destroy() {}
}
