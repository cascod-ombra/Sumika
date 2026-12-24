package android.webkit;

import java.lang.reflect.InvocationHandler;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Android's WebView offers its newer abilities by name, through objects that answer to any method. These are the ones
 * extensions use and Windows can do; for the others they have another way, or say that it is not supported.
 */
public final class WebViewExtras {
    private WebViewExtras() {}

    public static InvocationHandler factory() {
        return (proxy, method, args) -> switch (method.getName()) {
            case "getSupportedFeatures" -> new String[] {"DOCUMENT_START_SCRIPT:1", "MULTI_PROFILE", "CUSTOM_REQUEST_HEADERS"};
            case "createWebView" -> provider((WebView) args[0]);
            default -> throw new UnsupportedOperationException(method.getName());
        };
    }

    private static InvocationHandler provider(WebView view) {
        return (proxy, method, args) -> switch (method.getName()) {
            case "addDocumentStartJavaScript" -> {
                Runnable stop = view.addScript((String) args[0], origins(Arrays.asList((String[]) args[1])));
                yield (InvocationHandler) (p, m, a) -> {
                    if (m.getName().equals("remove")) stop.run();
                    return null;
                };
            }
            case "getProfile" -> profile(view);
            default -> throw new UnsupportedOperationException(method.getName());
        };
    }

    private static InvocationHandler profile(WebView view) {
        return (proxy, method, args) -> {
            switch (method.getName()) {
                case "addOriginMatchedHeader" -> view.addHeader((String) args[0], (String) args[1], origins((Collection<?>) args[2]));
                case "clearOriginMatchedHeader" -> view.clearHeader((String) args[0], args.length > 1 ? (String) args[1] : null);
                default -> throw new UnsupportedOperationException(method.getName());
            }
            return null;
        };
    }

    private static List<String> origins(Collection<?> rules) {
        List<String> all = rules.stream().map(String::valueOf).toList();
        for (String r : all) {
            if (!r.equals("*") && !r.matches("https?://[^/]+/?")) throw new IllegalArgumentException("not an origin: " + r);
        }
        return all;
    }
}
