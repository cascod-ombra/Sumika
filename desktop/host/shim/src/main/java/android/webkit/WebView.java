package android.webkit;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import sumika.Browser;

/**
 * The browser inside an app. The real one is in a process of the app that nobody sees (pages.rs); here is what an
 * extension asks of it and is told by it. A page is opened only when there is something to load.
 *
 * It calls objects an extension gave, so the sandbox takes this class for part of the extension.
 */
public class WebView extends ViewGroup {
    /** The longest answer an extension may give to a request of the page. */
    private static final int MAX_BODY = 16 << 20;

    private record Bound(Object object, List<Method> methods) {}

    private record Script(long n, String text, List<String> origins) {}

    private record Header(String name, String value, List<String> origins) {}

    private final Handler main = new Handler(Looper.getMainLooper());
    private final WebSettings settings = new WebSettings(this::settled);
    private final Map<String, Bound> bound = new ConcurrentHashMap<>();
    private final List<Script> scripts = new ArrayList<>();
    private final List<Header> headers = new ArrayList<>();
    private final Map<Long, ValueCallback<String>> results = new ConcurrentHashMap<>();
    private final AtomicLong numbers = new AtomicLong();
    /** As on Android, not on the main thread: one for what the page calls, a few for its requests. */
    private final ExecutorService calls = threads("JavaBridge", 1);
    private final ExecutorService requests = threads("page-requests", 6);
    private volatile WebViewClient client = new WebViewClient();
    private volatile WebChromeClient chrome = new WebChromeClient();
    private volatile String url;
    private volatile String title;
    /** The number of the page, or 0. */
    private volatile long page;
    private volatile boolean destroyed;

    public WebView(Context context) {
        super(context);
        Browser.get();
    }

    private static ExecutorService threads(String name, int most) {
        ThreadPoolExecutor e = new ThreadPoolExecutor(most, most, 5, TimeUnit.SECONDS, new LinkedBlockingQueue<>(5000), r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
        e.allowCoreThreadTimeOut(true);
        return e;
    }

    public static PackageInfo getCurrentWebViewPackage() { return null; }
    public static ClassLoader getWebViewClassLoader() { return WebView.class.getClassLoader(); }
    public static void setWebContentsDebuggingEnabled(boolean yes) {}

    public WebSettings getSettings() { return settings; }
    public WebViewClient getWebViewClient() { return client; }
    public WebChromeClient getWebChromeClient() { return chrome; }
    public void setWebChromeClient(WebChromeClient c) { chrome = c == null ? new WebChromeClient() : c; }

    public void setWebViewClient(WebViewClient c) {
        client = c == null ? new WebViewClient() : c;
        send("watch", Map.of("on", watches()));
        if (changed("shouldOverrideUrlLoading", String.class) || changed("shouldOverrideUrlLoading", WebResourceRequest.class)) {
            System.err.println("[page] this extension wants to decide on every address (shouldOverrideUrlLoading): not possible here");
        }
    }

    /** Whether the extension looks at the requests: if not, they do not wait for it. */
    private boolean watches() {
        return changed("shouldInterceptRequest", String.class) || changed("shouldInterceptRequest", WebResourceRequest.class);
    }

    private boolean changed(String method, Class<?> given) {
        try {
            return client.getClass().getMethod(method, WebView.class, given).getDeclaringClass() != WebViewClient.class;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    public synchronized void addJavascriptInterface(Object object, String name) {
        List<Method> methods = new ArrayList<>();
        for (Method m : object.getClass().getMethods()) {
            if (!m.isAnnotationPresent(JavascriptInterface.class)) continue;
            m.setAccessible(true);
            methods.add(m);
            if (m.getReturnType() != void.class && !m.getReturnType().getName().equals("kotlin.Unit")) {
                System.err.println("[page] " + name + "." + m.getName() + " returns a value, which does not reach the page here");
            }
        }
        bound.put(name, new Bound(object, methods));
        send("bridge", bridge(name, methods));
    }

    private static Map<String, Object> bridge(String name, List<Method> methods) {
        return Map.of("name", name, "methods", methods.stream().map(Method::getName).distinct().toList());
    }

    public synchronized void removeJavascriptInterface(String name) {
        if (bound.remove(name) != null) send("unbridge", Map.of("name", name));
    }

    /** Runs a script at the start of every document. Returns what stops it. */
    synchronized Runnable addScript(String text, List<String> origins) {
        Script s = new Script(numbers.incrementAndGet(), text, origins);
        scripts.add(s);
        send("script", script(s));
        return () -> {
            synchronized (this) {
                if (scripts.remove(s)) send("unscript", Map.of("n", s.n));
            }
        };
    }

    private static Map<String, Object> script(Script s) { return Map.of("n", s.n, "script", s.text, "origins", s.origins); }

    /** Sends a header with the requests to some sites. */
    synchronized void addHeader(String name, String value, List<String> origins) {
        clearHeader(name, value);
        headers.add(new Header(name, value, origins));
        send("header", Map.of("name", name, "value", value, "origins", origins));
    }

    synchronized void clearHeader(String name, String value) {
        if (headers.removeIf(h -> h.name.equalsIgnoreCase(name) && (value == null || h.value.equals(value)))) {
            Map<String, Object> m = new HashMap<>();
            m.put("name", name);
            m.put("old", value);
            send("header", m);
        }
    }

    private void settled() { send("settings", now()); }

    private Map<String, Object> now() {
        return Map.of("js", settings.getJavaScriptEnabled(), "images", settings.getLoadsImagesAutomatically() && !settings.getBlockNetworkImage(),
            "agent", settings.getUserAgentString());
    }

    @Override
    public void layout(int left, int top, int right, int bottom) {
        super.layout(left, top, right, bottom);
        send("size", Map.of("width", getWidth(), "height", getHeight()));
    }

    private synchronized void send(String op, Map<String, Object> what) {
        if (page != 0) Browser.get().order(page, op, what);
    }

    /** Opens the page if needed, with all that was decided before. */
    private synchronized boolean open() {
        if (destroyed) return false;
        if (page != 0) return true;
        Map<String, Object> how = new HashMap<>(now());
        how.put("width", getWidth() > 0 ? getWidth() : 1080);
        how.put("height", getHeight() > 0 ? getHeight() : 1920);
        long[] mine = {0};
        page = mine[0] = Browser.get().open((event, what) -> happened(mine, event, what), how);
        send("settings", now());
        send("watch", Map.of("on", watches()));
        bound.forEach((name, b) -> send("bridge", bridge(name, b.methods)));
        scripts.forEach(s -> send("script", script(s)));
        headers.forEach(h -> send("header", Map.of("name", h.name, "value", h.value, "origins", h.origins)));
        return true;
    }

    public void loadUrl(String address) { loadUrl(address, Map.of()); }

    public void loadUrl(String address, Map<String, String> with) {
        if (address.regionMatches(true, 0, "javascript:", 0, 11)) {
            evaluateJavascript(Uri.decode(address.substring(11)), null);
        } else if (open()) {
            send("load", Map.of("url", address.strip(), "headers", with == null ? Map.of() : Map.copyOf(with)));
        }
    }

    public void postUrl(String address, byte[] data) {
        if (!open()) return;
        send("load", Map.of("url", address, "post", Base64.getEncoder().encodeToString(data == null ? new byte[0] : data),
            "headers", Map.of("Content-Type", "application/x-www-form-urlencoded")));
    }

    public void loadData(String data, String mimeType, String encoding) {
        String text = "base64".equals(encoding) ? new String(Base64.getMimeDecoder().decode(data), java.nio.charset.StandardCharsets.UTF_8) : Uri.decode(data);
        loadDataWithBaseURL(null, text, mimeType, encoding, null);
    }

    public void loadDataWithBaseURL(String base, String data, String mimeType, String encoding, String history) {
        if (!open()) return;
        boolean web = base != null && (base.regionMatches(true, 0, "http://", 0, 7) || base.regionMatches(true, 0, "https://", 0, 8));
        send("data", Map.of("url", web ? base : "", "data", data == null ? "" : data, "mime", mimeType == null || mimeType.isBlank() ? "text/html" : mimeType));
    }

    public void evaluateJavascript(String script, ValueCallback<String> result) {
        if (!open()) return;
        Map<String, Object> what = new HashMap<>();
        what.put("script", script);
        if (result != null) {
            long n = numbers.incrementAndGet();
            results.put(n, result);
            what.put("n", n);
        }
        send("eval", what);
    }

    public String getUrl() { return url; }
    public String getOriginalUrl() { return url; }
    public String getTitle() { return title; }
    public void stopLoading() { send("stop", Map.of()); }
    public void reload() { send("reload", Map.of()); }
    public void clearCache(boolean files) {}
    public void clearHistory() {}
    public void clearFormData() {}
    public void onPause() {}
    public void onResume() {}
    public void pauseTimers() {}
    public void resumeTimers() {}

    public void destroy() {
        long last;
        synchronized (this) {
            destroyed = true;
            last = page;
            if (last == 0) return;
        }
        Browser.get().sync(last);
        synchronized (this) {
            send("close", Map.of());
            page = 0;
        }
        end();
    }

    private void end() {
        results.clear();
        calls.shutdown();
        requests.shutdown();
    }

    /** Called by the thread that reads from the app: only hands over. */
    private void happened(long[] mine, String event, Map<String, Object> v) {
        if (destroyed || (mine[0] != 0 && mine[0] != page)) return;
        String at = String.valueOf(v.get("url"));
        switch (event) {
            case "started" -> main.post(() -> {
                url = at;
                if (destroyed) return;
                chrome.onProgressChanged(this, 10);
                client.onPageStarted(this, at, (Bitmap) null);
            });
            case "finished" -> main.post(() -> {
                url = at;
                title = String.valueOf(v.get("title"));
                if (destroyed) return;
                // Extensions look for the cookies of the page as soon as it is there.
                Browser.get().sync(page);
                chrome.onReceivedTitle(this, title);
                chrome.onProgressChanged(this, 100);
                client.onPageFinished(this, at);
            });
            case "error" -> main.post(() -> {
                if (!destroyed) client.onReceivedError(this, new Request(at, "GET", true, Map.of()), new Failure(number(v.get("code")), String.valueOf(v.get("text"))));
            });
            case "status" -> main.post(() -> {
                if (destroyed) return;
                WebResourceResponse r = new WebResourceResponse(null, null, number(v.get("status")), "Error", Map.of(), null);
                client.onReceivedHttpError(this, new Request(at, "GET", v.get("main") == Boolean.TRUE, Map.of()), r);
            });
            case "result" -> {
                ValueCallback<String> to = results.remove(((Number) v.get("n")).longValue());
                if (to != null) main.post(() -> { if (!destroyed) to.onReceiveValue(String.valueOf(v.get("value"))); });
            }
            case "message" -> hand(calls, () -> called(v));
            case "request" -> {
                Object n = v.get("n");
                long p = page;
                // Not with send(): the extension may hold this object, and everybody waits for this thread.
                if (!hand(requests, () -> Browser.get().order(p, "answer", answer(n, v)))) Browser.get().order(p, "answer", Map.of("n", n));
            }
            case "gone" -> {
                results.clear();
                main.post(() -> {
                    synchronized (this) { page = 0; }
                    if (destroyed) return;
                    client.onReceivedError(this, new Request(url == null ? "about:blank" : url, "GET", true, Map.of()), new Failure(-1, String.valueOf(v.get("text"))));
                    if (!destroyed) client.onRenderProcessGone(this, new RenderProcessGoneDetail() {
                        @Override public boolean didCrash() { return false; }
                        @Override public int rendererPriorityAtExit() { return 0; }
                    });
                });
            }
            default -> {}
        }
    }

    private static boolean hand(ExecutorService to, Runnable r) {
        try {
            to.execute(r);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    private static int number(Object v) { return v instanceof Number n ? n.intValue() : 0; }

    private void called(Map<String, Object> v) {
        Bound b = bound.get(String.valueOf(v.get("name")));
        if (b == null || destroyed) return;
        List<?> given = (List<?>) v.get("args");
        Method best = null;
        for (Method m : b.methods) {
            if (m.getName().equals(v.get("method")) && (best == null || m.getParameterCount() == given.size())) best = m;
        }
        if (best == null) return;
        Object[] args = new Object[best.getParameterCount()];
        for (int i = 0; i < args.length; i++) args[i] = fit(i < given.size() ? given.get(i) : null, best.getParameterTypes()[i]);
        try {
            best.invoke(b.object, args);
        } catch (InvocationTargetException | IllegalAccessException | IllegalArgumentException e) {
            e.printStackTrace(System.err);
        }
    }

    /** A value of the page as the type a method wants: like Android, never an error. */
    private static Object fit(Object v, Class<?> type) {
        if (type == String.class || type == Object.class || type == CharSequence.class) {
            if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf(d.longValue());
            return v instanceof String || v instanceof Number || v instanceof Boolean ? String.valueOf(v) : null;
        }
        if (type == boolean.class || type == Boolean.class) return v instanceof Boolean b && b;
        Number n = v instanceof Number x ? x : 0;
        if (type == int.class || type == Integer.class) return n.intValue();
        if (type == long.class || type == Long.class) return n.longValue();
        if (type == float.class || type == Float.class) return n.floatValue();
        if (type == double.class || type == Double.class) return n.doubleValue();
        if (type.isArray() && !type.getComponentType().isPrimitive() && v instanceof List<?> l) {
            Object[] all = (Object[]) java.lang.reflect.Array.newInstance(type.getComponentType(), l.size());
            for (int i = 0; i < all.length; i++) all[i] = fit(l.get(i), type.getComponentType());
            return all;
        }
        return null;
    }

    /** What the extension answers to a request of the page; only the number lets the request go on. */
    private Map<String, Object> answer(Object n, Map<String, Object> v) {
        Map<String, Object> to = new LinkedHashMap<>();
        to.put("n", n);
        if (destroyed) return to;
        Map<String, String> with = new LinkedHashMap<>();
        ((Map<?, ?>) v.get("headers")).forEach((k, x) -> with.put(String.valueOf(k), String.valueOf(x)));
        try {
            WebResourceResponse r = client.shouldInterceptRequest(this, new Request(String.valueOf(v.get("url")), String.valueOf(v.get("method")), v.get("main") == Boolean.TRUE, with));
            if (r == null) return to;
            Map<String, String> back = new LinkedHashMap<>();
            if (r.getResponseHeaders() != null) r.getResponseHeaders().forEach((k, x) -> { if (k != null && x != null) back.put(k, x); });
            if (r.getMimeType() != null) {
                back.keySet().removeIf("Content-Type"::equalsIgnoreCase);
                back.put("Content-Type", r.getMimeType() + (r.getEncoding() == null ? "" : "; charset=" + r.getEncoding()));
            }
            InputStream from = r.getData();
            byte[] body = new byte[0];
            if (from != null) {
                try (from) { body = from.readNBytes(MAX_BODY + 1); }
                if (body.length > MAX_BODY) throw new IOException("an answer of more than 16 MB");
            }
            // Without a body the request has failed.
            to.put("status", from == null ? 404 : r.getStatusCode());
            to.put("reason", r.getReasonPhrase() == null ? "" : r.getReasonPhrase());
            to.put("headers", back);
            to.put("body", Base64.getEncoder().encodeToString(body));
        } catch (Throwable e) {
            e.printStackTrace(System.err);
            to.put("status", 502);
        }
        return to;
    }

    private record Request(String url, String method, boolean main, Map<String, String> headers) implements WebResourceRequest {
        @Override public Uri getUrl() { return Uri.parse(url); }
        @Override public boolean isForMainFrame() { return main; }
        @Override public boolean isRedirect() { return false; }
        @Override public boolean hasGesture() { return false; }
        @Override public String getMethod() { return method; }
        @Override public Map<String, String> getRequestHeaders() { return headers; }
    }

    private static final class Failure extends WebResourceError {
        private final int code;
        private final String text;

        Failure(int code, String text) {
            this.code = code;
            this.text = text;
        }

        @Override public int getErrorCode() { return code; }
        @Override public CharSequence getDescription() { return text; }
    }
}
