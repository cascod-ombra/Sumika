package android.app;

import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.widget.Button;

public class AlertDialog extends Dialog {
    protected AlertDialog(Context context) { super(context, 0); }

    public Button getButton(int which) { return null; }

    public static class Builder {
        private final Context context;

        public Builder(Context context) { this.context = context; }

        public Context getContext() { return context; }
        public Builder setTitle(CharSequence title) { return this; }
        public Builder setMessage(CharSequence message) { return this; }
        public Builder setView(View view) { return this; }
        public Builder setCancelable(boolean yes) { return this; }
        public Builder setPositiveButton(int text, DialogInterface.OnClickListener l) { return this; }
        public Builder setPositiveButton(CharSequence text, DialogInterface.OnClickListener l) { return this; }
        public Builder setNegativeButton(int text, DialogInterface.OnClickListener l) { return this; }
        public Builder setNegativeButton(CharSequence text, DialogInterface.OnClickListener l) { return this; }
        public Builder setOnDismissListener(DialogInterface.OnDismissListener l) { return this; }
        public AlertDialog create() { return new AlertDialog(context); }

        public AlertDialog show() {
            AlertDialog d = create();
            d.show();
            return d;
        }
    }
}
