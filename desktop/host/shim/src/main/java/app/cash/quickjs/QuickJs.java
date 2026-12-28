package app.cash.quickjs;

import java.io.Closeable;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import sumika.Native;

/** A small JavaScript engine, with the names and the habits of the one extensions find on Android. */
public final class QuickJs implements Closeable {
    private final int engine = Native.open();
    private volatile boolean closed;

    private QuickJs() {}

    public static QuickJs create() { return new QuickJs(); }

    public Object evaluate(String script) { return evaluate(script, "?"); }

    public Object evaluate(String script, String fileName) { return Native.evaluate(engine, script, fileName); }

    /** Not real bytecode: the script itself, for {@link #execute}. */
    public byte[] compile(String sourceCode, String fileName) {
        return (fileName + "\0" + sourceCode).getBytes(StandardCharsets.UTF_8);
    }

    public Object execute(byte[] compiled) {
        String s = new String(compiled, StandardCharsets.UTF_8);
        int cut = s.indexOf('\0');
        if (cut < 0) throw new QuickJsException("not a compiled script");
        return evaluate(s.substring(cut + 1), s.substring(0, cut));
    }

    /** Gives scripts a Java object, under a global name. */
    public <T> void set(String name, Class<T> type, T object) {
        Method[] methods = methods(type);
        if (!type.isInstance(object)) throw new IllegalArgumentException(object.getClass().getName() + " is not a " + type.getName());
        Native.bind(engine, name, object, methods);
    }

    /** Gives Java an object of the scripts. */
    public <T> T get(String name, Class<T> type) {
        methods(type);
        Native.invoke(engine, name, "", new Object[0]); // is it there?
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "QuickJs object " + name;
                };
            }
            Object r = Native.invoke(engine, name, m.getName(), args == null ? new Object[0] : args);
            return m.getReturnType() == void.class ? null : Native.as(r, m.getReturnType());
        }));
    }

    private static Method[] methods(Class<?> type) {
        if (!type.isInterface()) throw new UnsupportedOperationException("Only interfaces can be used. Received: " + type);
        Set<String> names = new HashSet<>();
        for (Method m : type.getMethods()) {
            if (!names.add(m.getName())) throw new UnsupportedOperationException(m.getName() + " is overloaded in " + type);
            m.setAccessible(true);
        }
        return type.getMethods();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        Native.close(engine);
    }
}
