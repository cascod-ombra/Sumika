package android.view;

public interface WindowManager {
    class LayoutParams extends ViewGroup.LayoutParams {
        public float alpha = 1f;
        public float dimAmount = 1f;
        public int flags;
        public int gravity;

        public LayoutParams() { super(MATCH_PARENT, MATCH_PARENT); }
    }
}
