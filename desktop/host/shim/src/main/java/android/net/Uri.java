package android.net;

import java.io.File;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Desktop Uri: parses like Android's StringUri for the parts extensions read. */
public abstract class Uri implements Comparable<Uri> {
    public static final Uri EMPTY = parse("");

    public static Uri parse(String uriString) {
        return new StringUri(uriString);
    }

    public static Uri fromFile(File file) {
        return parse(file.toURI().toString());
    }

    public static String encode(String s) {
        return encode(s, null);
    }

    public static String encode(String s, String allow) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || "_-!.~'()*".indexOf(c) >= 0 || (allow != null && allow.indexOf(c) >= 0);
            if (ok) sb.append(c);
            else for (byte b : String.valueOf(c).getBytes(StandardCharsets.UTF_8)) sb.append(String.format("%%%02X", b));
        }
        return sb.toString();
    }

    public static String decode(String s) {
        if (s == null) return null;
        return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    public abstract String getScheme();
    public abstract String getEncodedAuthority();
    public abstract String getEncodedPath();
    public abstract String getEncodedQuery();
    public abstract String getEncodedFragment();

    public String getAuthority() { return decode(getEncodedAuthority()); }
    public String getPath() { return decode(getEncodedPath()); }
    public String getQuery() { return decode(getEncodedQuery()); }
    public String getFragment() { return decode(getEncodedFragment()); }

    public String getHost() {
        String a = getEncodedAuthority();
        if (a == null) return null;
        int at = a.lastIndexOf('@');
        String h = at >= 0 ? a.substring(at + 1) : a;
        int colon = h.lastIndexOf(':');
        if (colon >= 0 && !h.endsWith("]")) h = h.substring(0, colon);
        return decode(h);
    }

    public int getPort() {
        String a = getEncodedAuthority();
        if (a == null) return -1;
        int colon = a.lastIndexOf(':');
        if (colon < 0 || a.endsWith("]")) return -1;
        try {
            return Integer.parseInt(a.substring(colon + 1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public List<String> getPathSegments() {
        String p = getEncodedPath();
        if (p == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String s : p.split("/")) if (!s.isEmpty()) out.add(decode(s));
        return out;
    }

    public String getLastPathSegment() {
        List<String> s = getPathSegments();
        return s.isEmpty() ? null : s.get(s.size() - 1);
    }

    public String getQueryParameter(String key) {
        List<String> v = getQueryParameters(key);
        return v.isEmpty() ? null : v.get(0);
    }

    public List<String> getQueryParameters(String key) {
        String q = getEncodedQuery();
        List<String> out = new ArrayList<>();
        if (q == null) return out;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            String k = decode(eq >= 0 ? pair.substring(0, eq) : pair);
            if (k.equals(key)) out.add(eq >= 0 ? decode(pair.substring(eq + 1).replace('+', ' ')) : "");
        }
        return out;
    }

    public Set<String> getQueryParameterNames() {
        String q = getEncodedQuery();
        Set<String> out = new LinkedHashSet<>();
        if (q == null) return out;
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            out.add(decode(eq >= 0 ? pair.substring(0, eq) : pair));
        }
        return out;
    }

    public boolean isAbsolute() { return getScheme() != null; }
    public boolean isRelative() { return getScheme() == null; }

    public Builder buildUpon() {
        return new Builder().scheme(getScheme()).encodedAuthority(getEncodedAuthority())
            .encodedPath(getEncodedPath()).encodedQuery(getEncodedQuery()).encodedFragment(getEncodedFragment());
    }

    @Override
    public int compareTo(Uri other) { return toString().compareTo(other.toString()); }

    @Override
    public boolean equals(Object o) { return o instanceof Uri && toString().equals(o.toString()); }

    @Override
    public int hashCode() { return toString().hashCode(); }

    public static final class Builder {
        private String scheme, authority, path, query, fragment;

        public Builder scheme(String s) { scheme = s; return this; }
        public Builder authority(String a) { authority = a == null ? null : encode(a, "@:[]"); return this; }
        public Builder encodedAuthority(String a) { authority = a; return this; }
        public Builder path(String p) { path = p == null ? null : encode(p, "/"); return this; }
        public Builder encodedPath(String p) { path = p; return this; }
        public Builder appendPath(String seg) { return appendEncodedPath(encode(seg)); }
        public Builder appendEncodedPath(String seg) {
            if (path == null || path.isEmpty()) path = "/" + seg;
            else path = (path.endsWith("/") ? path : path + "/") + (seg.startsWith("/") ? seg.substring(1) : seg);
            return this;
        }
        public Builder query(String q) { query = q == null ? null : encode(q, "=&"); return this; }
        public Builder encodedQuery(String q) { query = q; return this; }
        public Builder appendQueryParameter(String k, String v) {
            String pair = encode(k) + "=" + encode(v);
            query = query == null || query.isEmpty() ? pair : query + "&" + pair;
            return this;
        }
        public Builder clearQuery() { query = null; return this; }
        public Builder fragment(String f) { fragment = f == null ? null : encode(f); return this; }
        public Builder encodedFragment(String f) { fragment = f; return this; }

        public Uri build() {
            StringBuilder sb = new StringBuilder();
            if (scheme != null) sb.append(scheme).append(':');
            if (authority != null) sb.append("//").append(authority);
            if (path != null) {
                if (authority != null && !path.isEmpty() && !path.startsWith("/")) sb.append('/');
                sb.append(path);
            }
            if (query != null) sb.append('?').append(query);
            if (fragment != null) sb.append('#').append(fragment);
            return parse(sb.toString());
        }

        @Override
        public String toString() { return build().toString(); }
    }

    private static final class StringUri extends Uri {
        private final String s;
        private final String scheme, authority, path, query, fragment;

        StringUri(String s) {
            this.s = s;
            String rest = s;
            int hash = rest.indexOf('#');
            fragment = hash >= 0 ? rest.substring(hash + 1) : null;
            if (hash >= 0) rest = rest.substring(0, hash);
            int colon = rest.indexOf(':');
            int slash = rest.indexOf('/');
            int qm = rest.indexOf('?');
            if (colon > 0 && (slash < 0 || colon < slash) && (qm < 0 || colon < qm)) {
                scheme = rest.substring(0, colon);
                rest = rest.substring(colon + 1);
            } else {
                scheme = null;
            }
            int q = rest.indexOf('?');
            query = q >= 0 ? rest.substring(q + 1) : null;
            if (q >= 0) rest = rest.substring(0, q);
            if (rest.startsWith("//")) {
                int end = rest.indexOf('/', 2);
                authority = end >= 0 ? rest.substring(2, end) : rest.substring(2);
                path = end >= 0 ? rest.substring(end) : "";
            } else {
                authority = null;
                path = rest;
            }
        }

        @Override public String getScheme() { return scheme; }
        @Override public String getEncodedAuthority() { return authority; }
        @Override public String getEncodedPath() { return path; }
        @Override public String getEncodedQuery() { return query; }
        @Override public String getEncodedFragment() { return fragment; }
        @Override public String toString() { return s; }
    }
}
