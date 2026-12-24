package android.text;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HTML to plain text: tags become line breaks or nothing. */
public class Html {
    public static final int FROM_HTML_MODE_LEGACY = 0;
    public static final int FROM_HTML_MODE_COMPACT = 63;

    private static final Pattern ENTITY = Pattern.compile("&(#[xX]?[0-9a-fA-F]+|[a-zA-Z]+);");
    private static final Map<String, String> NAMED = Map.ofEntries(Map.entry("amp", "&"), Map.entry("lt", "<"), Map.entry("gt", ">"),
        Map.entry("quot", "\""), Map.entry("apos", "'"), Map.entry("nbsp", "\u00a0"), Map.entry("hellip", "\u2026"),
        Map.entry("mdash", "\u2014"), Map.entry("ndash", "\u2013"), Map.entry("lsquo", "\u2018"), Map.entry("rsquo", "\u2019"),
        Map.entry("ldquo", "\u201c"), Map.entry("rdquo", "\u201d"), Map.entry("copy", "\u00a9"));

    private Html() {}

    public static Spanned fromHtml(String source) { return fromHtml(source, FROM_HTML_MODE_LEGACY); }

    public static Spanned fromHtml(String source, int flags) {
        String s = source.replaceAll("(?s)<!--.*?-->", "").replaceAll("(?is)<(script|style)\\b.*?</\\1\\s*>", "")
            .replaceAll("\\s+", " ")
            .replaceAll("(?i) ?<br\\s*/?> ?", "\n")
            .replaceAll("(?i) ?</(p|div|h[1-6]|blockquote|ul|ol)\\s*> ?", "\n\n")
            .replaceAll("(?i) ?</li\\s*> ?", "\n")
            .replaceAll("</?[a-zA-Z!][^>]*>", "")
            .replaceAll("\n{3,}", "\n\n");
        Matcher m = ENTITY.matcher(s.strip());
        return new SpannableString(m.replaceAll(r -> Matcher.quoteReplacement(entity(r.group(), r.group(1)))));
    }

    private static String entity(String whole, String name) {
        if (!name.startsWith("#")) return NAMED.getOrDefault(name, whole);
        try {
            boolean hex = name.length() > 1 && (name.charAt(1) == 'x' || name.charAt(1) == 'X');
            return Character.toString(hex ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1)));
        } catch (IllegalArgumentException e) {
            return whole;
        }
    }

    public static String escapeHtml(CharSequence text) {
        StringBuilder out = new StringBuilder();
        text.toString().codePoints().forEach(c -> {
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                default -> {
                    if (c > 0x7E || c < ' ') out.append("&#").append(c).append(';');
                    else out.append((char) c);
                }
            }
        });
        return out.toString();
    }
}
