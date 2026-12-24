package android.graphics;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/** A picture in memory. Extensions use it to put scrambled pages back together. */
public final class Bitmap {
    static {
        // Otherwise Java keeps pictures in temporary files, which extensions may not write.
        ImageIO.setUseCache(false);
    }

    public enum Config { ALPHA_8, RGB_565, ARGB_4444, ARGB_8888, RGBA_F16, HARDWARE }

    public enum CompressFormat { JPEG, PNG, WEBP, WEBP_LOSSY, WEBP_LOSSLESS }

    /** Always TYPE_INT_ARGB. */
    final BufferedImage image;

    Bitmap(BufferedImage any) {
        if (any.getType() == BufferedImage.TYPE_INT_ARGB) {
            image = any;
        } else {
            image = new BufferedImage(any.getWidth(), any.getHeight(), BufferedImage.TYPE_INT_ARGB);
            draw(any, 0, 0);
        }
    }

    private void draw(BufferedImage from, int x, int y) {
        Graphics2D g = image.createGraphics();
        g.setComposite(AlphaComposite.Src);
        g.drawImage(from, x, y, null);
        g.dispose();
    }

    public static Bitmap createBitmap(int width, int height, Config config) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("width and height must be > 0");
        return new Bitmap(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB));
    }

    public static Bitmap createBitmap(int[] colors, int width, int height, Config config) {
        Bitmap b = createBitmap(width, height, config);
        b.setPixels(colors, 0, width, 0, 0, width, height);
        return b;
    }

    public static Bitmap createBitmap(Bitmap source) {
        return source.copy(Config.ARGB_8888, true);
    }

    public static Bitmap createBitmap(Bitmap source, int x, int y, int width, int height) {
        if (x < 0 || y < 0 || x + width > source.getWidth() || y + height > source.getHeight()) {
            throw new IllegalArgumentException("the part is outside the picture");
        }
        Bitmap b = createBitmap(width, height, Config.ARGB_8888);
        b.draw(source.image, -x, -y);
        return b;
    }

    public static Bitmap createScaledBitmap(Bitmap source, int width, int height, boolean filter) {
        Bitmap b = createBitmap(width, height, Config.ARGB_8888);
        Paint p = new Paint();
        p.setFilterBitmap(filter);
        new Canvas(b).drawBitmap(source, null, new Rect(0, 0, width, height), p);
        return b;
    }

    public Bitmap copy(Config config, boolean mutable) {
        return createBitmap(this, 0, 0, getWidth(), getHeight());
    }

    public int getWidth() { return image.getWidth(); }
    public int getHeight() { return image.getHeight(); }
    public Config getConfig() { return Config.ARGB_8888; }
    public int getByteCount() { return getWidth() * getHeight() * 4; }
    public boolean isMutable() { return true; }
    public boolean hasAlpha() { return true; }
    public void setHasAlpha(boolean yes) {}
    public boolean isRecycled() { return false; }
    public void recycle() {}
    public int getPixel(int x, int y) { return image.getRGB(x, y); }
    public void setPixel(int x, int y, int color) { image.setRGB(x, y, color); }

    public void getPixels(int[] pixels, int offset, int stride, int x, int y, int width, int height) {
        image.getRGB(x, y, width, height, pixels, offset, stride);
    }

    public void setPixels(int[] pixels, int offset, int stride, int x, int y, int width, int height) {
        image.setRGB(x, y, width, height, pixels, offset, stride);
    }

    public void eraseColor(int color) {
        int[] row = new int[getWidth()];
        Arrays.fill(row, color);
        for (int y = 0; y < getHeight(); y++) image.setRGB(0, y, row.length, 1, row, 0, row.length);
    }

    /** Java has no WebP writer: WebP is written as PNG, which every reader tells apart by its content. */
    public boolean compress(CompressFormat format, int quality, OutputStream stream) {
        try {
            if (format != CompressFormat.JPEG) return ImageIO.write(image, "png", stream);
            BufferedImage solid = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = solid.createGraphics();
            g.drawImage(image, 0, 0, Color.BLACK, null);
            g.dispose();
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            try (ImageOutputStream out = ImageIO.createImageOutputStream(stream)) {
                ImageWriteParam how = writer.getDefaultWriteParam();
                how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                how.setCompressionQuality(Math.max(0, Math.min(100, quality)) / 100f);
                writer.setOutput(out);
                writer.write(null, new IIOImage(solid, null, null), how);
            } finally {
                writer.dispose();
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public BufferedImage toBufferedImage() { return image; }
}
