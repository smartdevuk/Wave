package uk.smartdev.wave;

import android.graphics.*;
import android.view.Gravity;
import android.widget.TextView;
import android.util.TypedValue;
import static uk.smartdev.wave.Instruments.*;

/** One Quick Play card, cropped from the same 4 × 4 sleeve sheet as the desktop app. */
final class MixIcon extends SoYesArt.Cover {
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Rect source = new Rect();
    private final RectF bounds = new RectF();
    private final Bitmap sheet;
    private final int index;
    private LinearGradient gradient;

    MixIcon(MainActivity a, String name) {
        super(a, 11);
        sheet = SoYesArt.sleeves(a);
        switch (name) {
            case "Rock": index = 1; break;
            case "Pop": index = 2; break;
            case "Classical": index = 3; break;
            case "UK indie": index = 4; break;
            case "Christmas": index = 5; break;
            case "Summer": index = 6; break;
            case "All songs": index = 7; break;
            default: index = 0;
        }
        setBackground(a.box(TILE, 0, 11));
        setForeground(a.touch(0, 0x30ffffff, 11));
        setWillNotDraw(false);

        boolean compact = a.getResources().getConfiguration().screenWidthDp < 375;
        TextView label = a.title(name, 14);
        label.setTextColor(Color.WHITE);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setMaxLines(1);
        label.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, TypedValue.COMPLEX_UNIT_SP);
        label.setShadowLayer(a.dp(3), 0, a.dp(1), 0xff080c14);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams caption = new LayoutParams(LayoutParams.MATCH_PARENT, a.dp(24), Gravity.BOTTOM);
        caption.setMarginStart(a.dp(compact ? 7 : 10));
        caption.setMarginEnd(a.dp(compact ? 7 : 28));
        caption.bottomMargin = a.dp(5);
        addView(label, caption);

        Icon play = new Icon(a, "play", Color.WHITE, 11);
        play.setBackground(a.box(0xae0c151e, 0x6affffff, 10));
        LayoutParams badge = new LayoutParams(a.dp(18), a.dp(18),
                Gravity.END | (compact ? Gravity.TOP : Gravity.BOTTOM));
        badge.topMargin = badge.bottomMargin = a.dp(8);
        badge.setMarginEnd(a.dp(7));
        addView(play, badge);
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (w < 1 || h < 1) return;
        if (sheet != null) {
            int size = sheet.getWidth() / 4 - 4;
            int cx = Math.round(sheet.getWidth() * (index % 4 + .5f) / 4);
            int cy = Math.round(sheet.getHeight() * (index / 4 + .5f) / 4);
            int dx = Math.max(1, size * w / Math.max(w, h) / 2);
            int dy = Math.max(1, size * h / Math.max(w, h) / 2);
            source.set(cx - dx, cy - dy, cx + dx, cy + dy);
        }
        bounds.set(0, 0, w, h);
        gradient = new LinearGradient(0, 0, 0, h,
                new int[]{0x08040910, 0x2a040910, 0xe7060a11},
                new float[]{0, .33f, 1}, Shader.TileMode.CLAMP);
    }

    @Override protected void onDraw(Canvas canvas) {
        if (sheet != null) canvas.drawBitmap(sheet, source, bounds, ink);
        ink.setShader(gradient);
        canvas.drawRect(bounds, ink);
        ink.setShader(null);
    }
}
