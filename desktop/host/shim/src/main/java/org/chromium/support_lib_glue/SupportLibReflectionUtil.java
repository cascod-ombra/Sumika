package org.chromium.support_lib_glue;

import android.webkit.WebViewExtras;
import java.lang.reflect.InvocationHandler;

/** Where extensions look for what newer WebViews can do. */
public final class SupportLibReflectionUtil {
    private SupportLibReflectionUtil() {}

    public static InvocationHandler createWebViewProviderFactory() { return WebViewExtras.factory(); }
}
