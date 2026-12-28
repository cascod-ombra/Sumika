package android.media;

import android.graphics.Bitmap;
import java.util.List;

public class MediaMetadataRetriever implements AutoCloseable {
    public MediaMetadataRetriever() {
        throw new UnsupportedOperationException("This source hides its pages in a video, which does not work on Windows yet.");
    }

    public void setDataSource(MediaDataSource source) {}
    public String extractMetadata(int key) { return null; }
    public List<Bitmap> getFramesAtIndex(int first, int count) { return List.of(); }
    public void release() {}

    @Override
    public void close() {}
}
