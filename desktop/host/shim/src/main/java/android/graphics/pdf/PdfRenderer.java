package android.graphics.pdf;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;
import java.io.IOException;
import java.lang.ref.Cleaner;
import java.util.Arrays;
import sumika.Native;

/** PDF pages, drawn by the reader that Windows has. */
public final class PdfRenderer implements AutoCloseable {
    private static final long MAX_BYTES = 256L << 20;
    private static final int CHUNK = 4 << 20;
    /** Closes the documents that nobody closed: only a few can be open. */
    private static final Cleaner CLEANER = Cleaner.create();

    private final int pages;
    private int document;
    private Cleaner.Cleanable forgotten;

    public PdfRenderer(ParcelFileDescriptor file) throws IOException {
        if (file.getStatSize() > MAX_BYTES) throw new IOException("The PDF file is too large.");
        document = open();
        forgotten = CLEANER.register(this, closer(document));
        try {
            byte[] some = new byte[CHUNK];
            long at = 0;
            for (int n; (n = file.read(at, some)) > 0; at += n) {
                if (at + n > MAX_BYTES) throw new IOException("The PDF file is too large.");
                Native.pdf(Native.PDF_ADD, document, 0, 0, 0, n == some.length ? some : Arrays.copyOf(some, n));
            }
            pages = Native.pdf(Native.PDF_READ, document, 0, 0, 0, null)[0];
        } catch (Throwable e) {
            close();
            throw e;
        }
    }

    public int getPageCount() { return pages; }

    public Page openPage(int index) {
        if (index < 0 || index >= pages) throw new IllegalArgumentException("Invalid page index");
        try {
            return new Page(index, Native.pdf(Native.PDF_SIZE, document, index, 0, 0, null));
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public boolean shouldScaleForPrinting() { return false; }

    @Override
    public void close() {
        if (document == 0) return;
        document = 0;
        forgotten.clean();
    }

    private static int open() throws IOException {
        try {
            return Native.pdf(Native.PDF_NEW, 0, 0, 0, 0, null)[0];
        } catch (IOException e) {
            System.gc();
            try {
                Thread.sleep(300);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                throw e;
            }
            return Native.pdf(Native.PDF_NEW, 0, 0, 0, 0, null)[0];
        }
    }

    /** Must not hold the renderer, or it would never be forgotten. */
    private static Runnable closer(int document) {
        return () -> {
            try {
                Native.pdf(Native.PDF_CLOSE, document, 0, 0, 0, null);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        };
    }

    public final class Page implements AutoCloseable {
        public static final int RENDER_MODE_FOR_DISPLAY = 1;
        public static final int RENDER_MODE_FOR_PRINT = 2;

        private final int index;
        /** In points, 72 for an inch. */
        private final int[] size;

        private Page(int index, int[] size) {
            this.index = index;
            this.size = size;
        }

        public int getIndex() { return index; }
        public int getWidth() { return size[0]; }
        public int getHeight() { return size[1]; }

        /** Draws the page over the whole picture, or over a part of it. */
        public void render(Bitmap to, Rect clip, Matrix transform, int mode) {
            if (transform != null) throw new UnsupportedOperationException("PDF pages cannot be turned or moved on Windows yet.");
            int left = clip == null ? 0 : clip.left;
            int top = clip == null ? 0 : clip.top;
            int width = clip == null ? to.getWidth() : clip.width();
            int height = clip == null ? to.getHeight() : clip.height();
            if (width <= 0 || height <= 0 || left < 0 || top < 0 || left + width > to.getWidth() || top + height > to.getHeight()) {
                throw new IllegalArgumentException("the part is outside the picture");
            }
            try {
                to.setPixels(Native.pdf(Native.PDF_DRAW, document, index, width, height, null), 0, width, left, top, width, height);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }

        @Override
        public void close() {}
    }
}
