package android.graphics;

public final class Rect {
    public int left;
    public int top;
    public int right;
    public int bottom;

    public Rect() {}

    public Rect(int left, int top, int right, int bottom) { set(left, top, right, bottom); }

    public Rect(Rect r) { if (r != null) set(r); }

    public void set(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    public void set(Rect r) { set(r.left, r.top, r.right, r.bottom); }

    public int width() { return right - left; }
    public int height() { return bottom - top; }
    public int centerX() { return (left + right) >> 1; }
    public int centerY() { return (top + bottom) >> 1; }
    public float exactCenterX() { return (left + right) * 0.5f; }
    public float exactCenterY() { return (top + bottom) * 0.5f; }
    public boolean isEmpty() { return left >= right || top >= bottom; }
    public boolean contains(int x, int y) { return !isEmpty() && x >= left && x < right && y >= top && y < bottom; }
    public void offset(int dx, int dy) { set(left + dx, top + dy, right + dx, bottom + dy); }

    /** Becomes the common part; stays as it is, and says false, when there is none. */
    public boolean intersect(Rect r) {
        if (left >= r.right || r.left >= right || top >= r.bottom || r.top >= bottom) return false;
        set(Math.max(left, r.left), Math.max(top, r.top), Math.min(right, r.right), Math.min(bottom, r.bottom));
        return true;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Rect r && r.left == left && r.top == top && r.right == right && r.bottom == bottom;
    }

    @Override
    public int hashCode() { return ((left * 31 + top) * 31 + right) * 31 + bottom; }
}
