package android.os;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;

/** An open file. Only for reading: that is what PDF pages need. */
public class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY = 0x10000000;

    private final RandomAccessFile file;

    private ParcelFileDescriptor(RandomAccessFile file) { this.file = file; }

    public static ParcelFileDescriptor open(File file, int mode) throws FileNotFoundException {
        if (mode != MODE_READ_ONLY) throw new UnsupportedOperationException("only MODE_READ_ONLY");
        return new ParcelFileDescriptor(new RandomAccessFile(file, "r"));
    }

    public long getStatSize() {
        try {
            return file.length();
        } catch (IOException e) {
            return -1;
        }
    }

    /** Desktop only: fills `to` from a point of the file. How much was read, or -1 at the end. */
    public synchronized int read(long from, byte[] to) throws IOException {
        file.seek(from);
        return file.read(to);
    }

    @Override
    public void close() throws IOException { file.close(); }
}
