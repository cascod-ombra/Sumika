package sumika;

import java.io.File;
import java.net.URISyntaxException;
import java.security.AccessController;
import java.security.PrivilegedAction;

/** Loads the library on its own authority, even when an extension is who needs it. Nothing else belongs here. */
final class NativeFile {
    private NativeFile() {}

    static void load() {
        AccessController.doPrivileged((PrivilegedAction<Void>) () -> {
            try {
                File jar = new File(NativeFile.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                System.load(new File(jar.getParentFile(), "sumika_native.dll").getPath());
            } catch (URISyntaxException e) {
                throw new UnsatisfiedLinkError(e.getMessage());
            }
            return null;
        });
    }
}
