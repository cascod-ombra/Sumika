package android.webkit;

public class WebChromeClient {
    public void onProgressChanged(WebView view, int progress) {}

    public boolean onConsoleMessage(ConsoleMessage message) { return false; }
}
