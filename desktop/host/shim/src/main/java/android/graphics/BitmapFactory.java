package android.graphics;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

public final class BitmapFactory {
    /** As much as a very long page needs; more than this would fill the memory of the process. */
    private static final long MAX_PIXELS = 100_000_000L;

    public static class Options {
        public boolean inMutable;
        public boolean inJustDecodeBounds;
        public int inSampleSize = 1;
        public Bitmap.Config inPreferredConfig = Bitmap.Config.ARGB_8888;
        public int outWidth = -1;
        public int outHeight = -1;
        public String outMimeType;
    }

    private BitmapFactory() {}

    public static Bitmap decodeStream(InputStream is) { return decodeStream(is, null, null); }

    public static Bitmap decodeStream(InputStream is, Rect padding, Options options) {
        if (is == null) return null;
        try {
            return decode(is.readAllBytes(), options);
        } catch (IOException e) {
            return null;
        }
    }

    public static Bitmap decodeByteArray(byte[] data, int offset, int length) {
        return decodeByteArray(data, offset, length, null);
    }

    public static Bitmap decodeByteArray(byte[] data, int offset, int length, Options options) {
        return decodeStream(new ByteArrayInputStream(data, offset, length), null, options);
    }

    private static Bitmap smaller(Bitmap b, Options options) {
        int by = options == null ? 1 : Integer.highestOneBit(Math.max(1, options.inSampleSize));
        return by == 1 ? b : Bitmap.createScaledBitmap(b, Math.max(1, b.getWidth() / by), Math.max(1, b.getHeight() / by), true);
    }

    private static Bitmap decode(byte[] data, Options options) throws IOException {
        if (data.length > 12 && data[0] == 'R' && data[1] == 'I' && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            int[] p = sumika.Native.decodeWebp(data); // Java cannot read WebP
            if (p == null) return null;
            if (options != null) {
                options.outWidth = p[0];
                options.outHeight = p[1];
                options.outMimeType = "image/webp";
                if (options.inJustDecodeBounds) return null;
            }
            Bitmap b = Bitmap.createBitmap(p[0], p[1], Bitmap.Config.ARGB_8888);
            b.setPixels(p, 2, p[0], 0, 0, p[0], p[1]);
            return smaller(b, options);
        }
        new Bitmap(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)); // sets ImageIO up
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return null;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (options != null) {
                    options.outWidth = w;
                    options.outHeight = h;
                    options.outMimeType = "image/" + reader.getFormatName().toLowerCase(java.util.Locale.ROOT).replace("jpg", "jpeg");
                    if (options.inJustDecodeBounds) return null;
                }
                if ((long) w * h > MAX_PIXELS) return null;
                Bitmap b = new Bitmap(reader.read(0));
                return smaller(b, options);
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException e) {
            return null; // a broken picture
        }
    }
}
