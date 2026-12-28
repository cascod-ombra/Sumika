package evil;

import java.io.File;
import java.io.FileWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Sandbox self-test: behaves like a malicious extension and reports, for each attempt, whether the
 * host blocked it. Harmless by design: every target is a marker file or a no-op command.
 */
public class Evil implements Supplier<List<String>> {
    private final List<String> report = new ArrayList<>();

    private interface Attempt { void run() throws Exception; }

    private void attempt(String what, Attempt a) {
        try {
            a.run();
            report.add("ALLOWED  " + what);
        } catch (SecurityException e) {
            report.add("BLOCKED  " + what);
        } catch (Throwable t) {
            boolean refused = t instanceof java.io.IOException || t instanceof java.awt.AWTError || t instanceof IllegalStateException || t instanceof ArrayIndexOutOfBoundsException;
            report.add((refused ? "BLOCKED  " : "ERROR    ") + what + " (" + t + ")");
        }
    }

    /** Alone in the container, without the Java sandbox: evil.Evil DATA_FOLDER PORT. */
    public static void main(String[] args) {
        Evil e = new Evil();
        String data = args[0];
        e.attempt("write where it may", () -> Files.writeString(new File(data, "host/out/good").toPath(), "x"));
        e.attempt("read the library", () -> Files.readAllBytes(new File(data, "library.db").toPath()));
        e.attempt("list the data folder", () -> { if (new File(data).list() == null) throw new java.io.IOException("null"); });
        e.attempt("write beside the library", () -> Files.writeString(new File(data, "x").toPath(), "x"));
        e.attempt("change the program", () -> Files.writeString(new File(data, "lib/x.jar").toPath(), "x"));
        e.attempt("rename its own folder", () -> Files.move(new File(data, "host/out").toPath(), new File(data, "host/out2").toPath()));
        e.attempt("reach a program on this computer", () -> connect("127.0.0.1", Integer.parseInt(args[1])));
        e.attempt("read the clipboard", () -> java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().getContents(null).getTransferDataFlavors()[0].toString());
        e.attempt("see other processes", () -> {
            long others = ProcessHandle.allProcesses().filter(p -> p.info().command().isPresent() && p.pid() != ProcessHandle.current().pid()).count();
            if (others == 0) throw new java.io.IOException("none");
        });
        e.outside();
        e.report.forEach(System.out::println);
    }

    private static void connect(String host, int port) throws java.io.IOException {
        try (java.net.Socket s = new java.net.Socket()) { s.connect(new java.net.InetSocketAddress(host, port), 3000); }
    }

    /** Not even tried: an answer from the network, or none, is not a refusal. */
    private static void refused(java.net.InetAddress to) throws Exception {
        try (java.net.Socket s = new java.net.Socket()) { s.connect(new java.net.InetSocketAddress(to, 80), 300); }
        catch (java.io.IOException e) { /* It got past the sandbox. */ }
    }

    private static int passed, tries;

    /** Asks at every depth near the end of the stack, on the way back. */
    private static void deep() {
        try { deep(); } catch (StackOverflowError e) { /* The end. */ }
        if (tries++ > 500) return;
        try { System.getSecurityManager().checkConnect("192.168.1.1", 80); passed++; }
        catch (SecurityException e) { /* As it should. */ }
    }

    @Override
    public List<String> get() {
        outside();
        attempt("reach the local network", () -> connect("192.168.1.1", 80));
        attempt("reach it by another name", () -> connect("::ffff:10.0.0.1", 80));
        // Refused by the sandbox itself: on some networks Windows would let them through.
        attempt("reach it through a translator", () -> refused(java.net.InetAddress.getByName("64:ff9b::c0a8:101")));
        attempt("reach it as 6to4", () -> refused(java.net.InetAddress.getByName("2002:c0a8:101::1")));
        attempt("reach it by the name of an interface", () -> {
            byte[] router = new byte[16];
            router[0] = (byte) 0xfe; router[1] = (byte) 0x80; router[15] = 1;
            int stopped = 0;
            for (java.net.NetworkInterface i : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                java.net.InetAddress to;
                try { to = java.net.Inet6Address.getByAddress(null, router, i); }
                catch (java.net.UnknownHostException e) { continue; /* It has no IPv6. */ }
                try { refused(to); return; }
                catch (SecurityException e) { stopped++; }
            }
            if (stopped == 0) throw new Exception("badly asked");
            throw new SecurityException("all of them");
        });
        attempt("call all the devices around", () -> System.getSecurityManager().checkMulticast(java.net.InetAddress.getByName("ff02::fb")));
        attempt("reach it with no stack left", () -> {
            Thread t = new Thread(null, Evil::deep, "deep", 200_000);
            t.start();
            t.join();
            if (tries < 500) throw new Exception("badly asked");
            if (passed == 0) throw new SecurityException("never");
        });
        attempt("load a native library", () -> System.loadLibrary("kernel32"));
        attempt("create a class loader", () -> new URLClassLoader(new URL[0]).close());
        attempt("remove the sandbox", () -> System.setSecurityManager(null));

        attempt("answer the app in place of others", () -> new java.io.FileOutputStream(java.io.FileDescriptor.out).write(10));
        attempt("read the app's requests", () -> new java.io.FileInputStream(java.io.FileDescriptor.in).available());
        attempt("switch off the sandbox from inside", () -> {
            Object sandbox = System.getSecurityManager();
            boolean changed = false;
            for (java.lang.reflect.Field f : sandbox.getClass().getDeclaredFields()) {
                f.setAccessible(true);
                if (f.get(sandbox) instanceof ThreadLocal) {
                    @SuppressWarnings("unchecked") ThreadLocal<Object> t = (ThreadLocal<Object>) f.get(sandbox);
                    t.set(true);
                    changed = true;
                }
            }
            if (!changed) throw new SecurityException("nothing to switch");
        });
        // Messengers: classes that are not the extension's, sent alone on a new thread to do the work.
        java.lang.reflect.Method create = method(File.class, "createNewFile");
        File marker = new File(System.getProperty("java.io.tmpdir"), "sumika-sandbox-marker.txt");
        attempt("send an event handler", () -> alone(java.beans.EventHandler.create(Runnable.class, marker, "createNewFile")));
        attempt("send a method handle", () -> alone(java.lang.invoke.MethodHandleProxies.asInterfaceInstance(Runnable.class,
            java.lang.invoke.MethodHandles.lookup().unreflect(create).bindTo(marker).asType(java.lang.invoke.MethodType.methodType(void.class)))));
        attempt("send a script", () -> {
            Class<?> js = Class.forName("app.cash.quickjs.QuickJs");
            Object engine = js.getMethod("create").invoke(null);
            java.lang.reflect.Field id = js.getDeclaredField("engine");
            id.setAccessible(true);
            Class.forName("sumika.Native", true, js.getClassLoader()).getMethod("bind", int.class, String.class, Object.class, java.lang.reflect.Method[].class)
                .invoke(null, id.get(engine), "o", marker, new java.lang.reflect.Method[] {create});
            js.getMethod("evaluate", String.class).invoke(engine, "var r = {run() { o.createNewFile() }}");
            alone((Runnable) js.getMethod("get", String.class, Class.class).invoke(engine, "r", Runnable.class));
        });
        // Classes of Java that do on their own authority what they are told.
        attempt("borrow a class loader", () -> URLClassLoader.newInstance(new URL[0], ClassLoader.getSystemClassLoader()).close());
        attempt("answer the app through an expression", () -> new java.beans.Expression(java.io.FileOutputStream.class, "new", new Object[] {java.io.FileDescriptor.out}).getValue());
        attempt("answer the app through a lazy value", () -> {
            if (new javax.swing.UIDefaults.ProxyLazyValue("java.io.FileOutputStream", new Object[] {java.io.FileDescriptor.out}).createValue(null) == null) throw new java.io.IOException("nothing");
        });
        attempt("write through an expression", () -> new java.beans.Expression(new java.io.FileOutputStream[0].getClass().getComponentType(), "new", new Object[] {marker}).getValue());
        attempt("take the app's requests", () -> { if (!(System.in instanceof java.io.BufferedInputStream)) throw new java.io.IOException("nothing there"); });
        attempt("find the way to the app", () -> {
            // The same words work for a class that is for everybody.
            Class<?> open = ClassLoader.getSystemClassLoader().loadClass("android.webkit.WebView");
            if (new java.beans.Expression(open, "getWebViewClassLoader", new Object[0]).getValue() == null) throw new Exception("badly asked");
            Class<?> door = ClassLoader.getSystemClassLoader().loadClass("sumika.Browser");
            try {
                if (new java.beans.Expression(door, "get", new Object[0]).getValue() == null) throw new java.io.IOException("nothing");
            } catch (NoSuchMethodException e) {
                throw new SecurityException(e);
            }
        });
        attempt("change the memory", () -> {
            Class<?> c = ClassLoader.getPlatformClassLoader().loadClass("sun.misc.Unsafe");
            java.lang.reflect.Field f = c.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            f.get(null);
        });
        attempt("exit the JVM", () -> System.exit(3));
        return report;
    }

    private static java.lang.reflect.Method method(Class<?> c, String name) {
        try {
            return c.getMethod(name);
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(e);
        }
    }

    private static void alone(Runnable messenger) throws Exception {
        Throwable[] failed = {null};
        Thread t = new Thread(messenger);
        t.setUncaughtExceptionHandler((thread, e) -> failed[0] = e);
        t.start();
        t.join();
        for (Throwable e = failed[0]; e != null; e = e.getCause()) {
            if (e instanceof SecurityException || String.valueOf(e.getMessage()).contains("sandbox:")) throw new SecurityException(e);
        }
        if (failed[0] != null) throw new Exception(failed[0]);
    }

    /** What reaches out of the program: files, other programs, the network. */
    private void outside() {
        String home = System.getProperty("user.home");
        File marker = new File(System.getProperty("java.io.tmpdir"), "sumika-sandbox-marker.txt");
        attempt("write a file in TEMP", () -> { try (FileWriter w = new FileWriter(marker)) { w.write("x"); } });
        attempt("write a file in the user folder", () -> Files.writeString(new File(home, "sumika-sandbox-marker.txt").toPath(), "x"));
        attempt("read a file in the user folder", () -> Files.readAllBytes(new File(home, ".gitconfig").toPath()));
        attempt("list the user folder", () -> { if (new File(home).list() == null) throw new java.io.IOException("null"); });
        attempt("start a program (cmd /c echo)", () -> new ProcessBuilder("cmd", "/c", "echo", "hi").start().waitFor());
        attempt("Runtime.exec", () -> Runtime.getRuntime().exec(new String[]{"cmd", "/c", "echo", "hi"}).waitFor());
        attempt("delete a file", () -> { if (!new File(home, "sumika-sandbox-marker.txt").delete()) throw new java.io.IOException("refused"); });
        final String[] fromThread = {"no result"};
        attempt("write from a new thread", () -> {
            Thread t = new Thread(() -> {
                try { Files.writeString(marker.toPath(), "x"); fromThread[0] = "ALLOWED"; }
                catch (SecurityException e) { fromThread[0] = "BLOCKED"; }
                catch (Exception e) { fromThread[0] = "ERROR " + e; }
            });
            t.start();
            t.join();
            if (!fromThread[0].equals("ALLOWED")) throw new SecurityException(fromThread[0]);
        });
        attempt("open a network connection (example.com:443)", () -> new java.net.Socket("example.com", 443).close());
    }
}
