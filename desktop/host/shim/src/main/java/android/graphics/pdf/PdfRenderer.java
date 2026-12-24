package android.graphics.pdf;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.ParcelFileDescriptor;

public final class PdfRenderer implements AutoCloseable {
    public PdfRenderer(ParcelFileDescriptor file) {
        throw new UnsupportedOperationException("This source publishes PDF files, which do not work on Windows yet.");
    }

    public int getPageCount() { return 0; }

    public Page openPage(int index) { return new Page(); }

    @Override
    public void close() {}

    public final class Page implements AutoCloseable {
        public static final int RENDER_MODE_FOR_DISPLAY = 1;

        private Page() {}

        public int getWidth() { return 0; }
        public int getHeight() { return 0; }
        public void render(Bitmap to, Rect clip, Matrix transform, int mode) {}

        @Override
        public void close() {}
    }
}
