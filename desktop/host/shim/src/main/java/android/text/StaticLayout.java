package android.text;

import android.graphics.Canvas;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;

/** Text broken into lines that fit a width. */
public class StaticLayout extends Layout {
    private final List<String> lines = new ArrayList<>();
    private final TextPaint paint;
    private final int width;
    private final Alignment align;
    private final float lineHeight;

    public StaticLayout(CharSequence text, TextPaint paint, int width, Alignment align, float spacingMult, float spacingAdd, boolean pad) {
        this.paint = paint;
        this.width = width;
        this.align = align;
        lineHeight = (paint.descent() - paint.ascent()) * spacingMult + spacingAdd;
        for (String paragraph : text.toString().split("\n", -1)) breakUp(paragraph);
    }

    private void breakUp(String s) {
        BreakIterator words = BreakIterator.getLineInstance();
        words.setText(s);
        int start = 0;
        int fits = 0;
        for (int end = words.next(); end != BreakIterator.DONE; end = words.next()) {
            if (paint.measureText(s.substring(start, end).stripTrailing()) <= width) {
                fits = end;
                continue;
            }
            if (fits > start) {
                lines.add(s.substring(start, fits).stripTrailing());
                start = fits;
            }
            // A single word longer than the line is cut where it stops fitting.
            while (paint.measureText(s.substring(start, end).stripTrailing()) > width) {
                int cut = s.offsetByCodePoints(start, 1);
                while (cut < end) {
                    int next = s.offsetByCodePoints(cut, 1);
                    if (paint.measureText(s.substring(start, next)) > width) break;
                    cut = next;
                }
                if (cut >= end) break;
                lines.add(s.substring(start, cut));
                start = cut;
            }
            fits = end;
        }
        lines.add(s.substring(start).stripTrailing());
    }

    @Override
    public int getHeight() { return (int) Math.ceil(lines.size() * lineHeight); }

    @Override
    public int getLineCount() { return lines.size(); }

    public int getWidth() { return width; }

    @Override
    public void draw(Canvas canvas) {
        float y = -paint.ascent();
        for (String line : lines) {
            float free = align == Alignment.ALIGN_NORMAL ? 0 : width - paint.measureText(line);
            canvas.drawText(line, align == Alignment.ALIGN_CENTER ? free / 2 : free, y, paint);
            y += lineHeight;
        }
    }
}
