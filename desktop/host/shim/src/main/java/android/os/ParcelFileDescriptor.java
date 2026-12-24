package android.os;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;

public class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY = 0x10000000;

    private ParcelFileDescriptor() {}

    public static ParcelFileDescriptor open(File file, int mode) throws FileNotFoundException {
        if (!file.isFile()) throw new FileNotFoundException(file.getName());
        return new ParcelFileDescriptor();
    }

    @Override
    public void close() {}
}
