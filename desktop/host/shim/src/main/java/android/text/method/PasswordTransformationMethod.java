package android.text.method;

import android.view.View;

public class PasswordTransformationMethod implements TransformationMethod {
    private static final PasswordTransformationMethod ONE = new PasswordTransformationMethod();

    public static PasswordTransformationMethod getInstance() { return ONE; }

    @Override
    public CharSequence getTransformation(CharSequence source, View view) { return "\u2022".repeat(source.length()); }
}
