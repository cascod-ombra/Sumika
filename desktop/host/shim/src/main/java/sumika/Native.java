package sumika;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** The door to `sumika_native.dll` (WebP, PDF and JavaScript), loaded the first time something needs it.
 * Scripts can call Java through here, so the sandbox takes this class for part of the extension. */
public final class Native {
    static {
        NativeFile.load();
    }

    private static final int OPEN = 0;
    private static final int CLOSE = 1;
    private static final int EVALUATE = 2;
    private static final int BIND = 3;
    private static final int INVOKE = 4;

    private Native() {}

    private static native byte[] js(int what, int engine, byte[] given);

    private static native int[] webp(byte[] file);

    private static native int[] pdf(int what, int document, int page, int width, int height, byte[] some, String[] failed);

    /** Width, height and then the pixels, or null if the picture is broken. */
    public static int[] decodeWebp(byte[] file) { return webp(file); }

    public static final int PDF_NEW = 0;
    public static final int PDF_ADD = 1;
    public static final int PDF_READ = 2;
    public static final int PDF_SIZE = 3;
    public static final int PDF_DRAW = 4;
    public static final int PDF_CLOSE = 5;

    /** A step of a PDF document, by its number: see `pdf.rs`. */
    public static int[] pdf(int what, int document, int page, int width, int height, byte[] some) throws IOException {
        String[] failed = {null};
        int[] r = pdf(what, document, page, width, height, some, failed);
        if (r == null) throw new IOException(failed[0] == null ? "The PDF file could not be read." : failed[0]);
        return r;
    }

    /** Java objects scripts can call, by engine and number. */
    private static final Map<Integer, Map<Integer, Bound>> BOUND = new HashMap<>();

    private record Bound(Object object, Method[] methods) {}

    public static int open() { return (Integer) ask(OPEN, 0); }

    public static void close(int engine) {
        ask(CLOSE, engine);
        synchronized (BOUND) { BOUND.remove(engine); }
    }

    public static Object evaluate(int engine, String script, String file) { return ask(EVALUATE, engine, script, file); }

    public static Object invoke(int engine, String name, String method, Object[] args) {
        Object[] all = new Object[2 + args.length];
        all[0] = name;
        all[1] = method;
        System.arraycopy(args, 0, all, 2, args.length);
        return ask(INVOKE, engine, all);
    }

    public static void bind(int engine, String name, Object object, Method[] methods) {
        int id;
        synchronized (BOUND) {
            Map<Integer, Bound> mine = BOUND.computeIfAbsent(engine, k -> new HashMap<>());
            id = mine.size();
            mine.put(id, new Bound(object, methods));
        }
        Object[] all = new Object[2 + methods.length];
        all[0] = name;
        all[1] = id;
        for (int i = 0; i < methods.length; i++) all[2 + i] = methods[i].getName();
        ask(BIND, engine, all);
    }

    /** Called by the library when a script calls a Java object. */
    @SuppressWarnings("unused")
    private static byte[] called(int engine, int object, int method, byte[] given) {
        try {
            Bound b;
            synchronized (BOUND) { b = BOUND.get(engine).get(object); }
            Method m = b.methods[method];
            Object[] from = (Object[]) read(given);
            Class<?>[] types = m.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < args.length; i++) args[i] = as(i < from.length ? from[i] : null, types[i]);
            return write(m.invoke(b.object, args), 's');
        } catch (Throwable e) {
            Throwable t = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            return write(String.valueOf(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage()), 'e');
        }
    }

    /** JavaScript has one kind of number: gives it the one Java asks for. */
    public static Object as(Object v, Class<?> type) {
        if (v instanceof Number n) {
            if (type == int.class || type == Integer.class) return n.intValue();
            if (type == long.class || type == Long.class) return n.longValue();
            if (type == double.class || type == Double.class) return n.doubleValue();
            if (type == float.class || type == Float.class) return n.floatValue();
        }
        if (v == null && type.isPrimitive() && type != void.class) throw new IllegalArgumentException("a " + type + " was expected and not null");
        return v;
    }

    private static Object ask(int what, int engine, Object... given) { return read(js(what, engine, write(given, 's'))); }

    /** The other half is `Coded` in native/src/lib.rs. */
    private static byte[] write(Object v, char text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            write(v, text, new DataOutputStream(bytes), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    private static void write(Object v, char text, DataOutputStream to, int depth) throws IOException {
        if (v instanceof CharSequence s) {
            byte[] b = s.toString().getBytes(StandardCharsets.UTF_8);
            to.writeByte(text);
            to.writeInt(b.length);
            to.write(b);
        } else if (v instanceof Boolean b) {
            to.writeByte(b ? 't' : 'f');
        } else if (v instanceof Integer || v instanceof Short || v instanceof Byte) {
            to.writeByte('i');
            to.writeInt(((Number) v).intValue());
        } else if (v instanceof Number n) {
            to.writeByte('d');
            to.writeDouble(n.doubleValue());
        } else if (v != null && v.getClass().isArray() && depth < 60) {
            int n = java.lang.reflect.Array.getLength(v);
            to.writeByte('a');
            to.writeInt(n);
            for (int i = 0; i < n; i++) write(java.lang.reflect.Array.get(v, i), 's', to, depth + 1);
        } else {
            to.writeByte('n');
        }
    }

    private static Object read(byte[] b) {
        try {
            return read(new DataInputStream(new ByteArrayInputStream(b)));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object read(DataInputStream from) throws IOException {
        char tag = (char) from.readByte();
        return switch (tag) {
            case 't' -> true;
            case 'f' -> false;
            case 'i' -> from.readInt();
            case 'd' -> from.readDouble();
            case 's', 'e' -> {
                String s = new String(from.readNBytes(from.readInt()), StandardCharsets.UTF_8);
                if (tag == 'e') throw new app.cash.quickjs.QuickJsException(s);
                yield s;
            }
            case 'a' -> {
                Object[] all = new Object[from.readInt()];
                for (int i = 0; i < all.length; i++) all[i] = read(from);
                yield all;
            }
            default -> null;
        };
    }
}
