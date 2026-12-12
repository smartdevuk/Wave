package uk.smartdev.wave;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.widget.FrameLayout;
import java.io.IOException;
import java.io.InputStream;
import static uk.smartdev.wave.Instruments.*;

/** Shared artwork. Keep a single copy of each image across tabs and activity recreation. */
final class SoYesArt {
    private SoYesArt() {}
    private static Bitmap city, sleeves;
    private static Typeface display;

    static Typeface display(Context context) {
        if (display == null) {
            display = new Typeface.Builder(context.getAssets(), "fonts/SpaceGrotesk.ttf")
                    .setFontVariationSettings("'wght' 700")
                    .setWeight(700)
                    .setFallback("sans-serif")
                    .build();
            if (display == null) display = Typeface.DEFAULT_BOLD;
        }
        return display;
    }

    static Bitmap sleeves(Context context) {
        if (sleeves == null) sleeves = decode(context, "sleeves.webp", 1);
        return sleeves;
    }

    private static Bitmap decode(Context context, String name, int sample) {
        try (InputStream stream = context.getAssets().open(name)) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            options.inScaled = false;
            return BitmapFactory.decodeStream(stream, null, options);
        } catch (IOException e) {
            return null;
        }
    }

    static Drawable player(Context context, boolean stream) {
        if (city == null) city = decode(context, "night.webp", 2);
        return new Night(city, context, stream);
    }

    /** Match Android's rounded view outline on software-rendered canvases as well. */
    static class Cover extends FrameLayout {
        private final float radius;
        private final Path path = new Path();

        Cover(Context context, int cornerDp) {
            super(context);
            radius = px(context, cornerDp);
            setClipToOutline(true);
        }

        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            super.onSizeChanged(w, h, oldW, oldH);
            path.rewind();
            path.addRoundRect(0, 0, w, h, radius, radius, Path.Direction.CW);
        }

        @Override public void draw(Canvas canvas) {
            if (canvas.isHardwareAccelerated() || !getClipToOutline()) {
                super.draw(canvas);
                return;
            }
            int save = canvas.save();
            canvas.clipPath(path);
            super.draw(canvas);
            canvas.restoreToCount(save);
        }
    }

    /** A dark fade protects the waveform and labels even when the card grows with the text size. */
    private static final class Night extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF image = new RectF(), frame = new RectF();
        private final Path clip = new Path();
        private final float radius, stroke;
        private final Bitmap skyline;
        private final boolean stream;
        private LinearGradient shade, fade;
        private int alpha = 255;

        Night(Bitmap bitmap, Context context, boolean stream) {
            skyline = bitmap;
            this.stream = stream;
            radius = px(context, 18);
            stroke = Math.max(1, px(context, .8f));
        }

        @Override protected void onBoundsChange(Rect bounds) {
            float w = bounds.width(), h = bounds.height();
            if (w < 1 || h < 1) return;
            frame.set(bounds);
            frame.inset(stroke / 2, stroke / 2);
            clip.rewind();
            clip.addRoundRect(frame, radius, radius, Path.Direction.CW);
            float height = Math.min(h * (stream ? .67f : .65f), w * .50f);
            float right = bounds.right + height * .24f;
            image.set(right - 3 * height, bounds.top, right, bounds.top + height);
            shade = new LinearGradient(bounds.left, 0, bounds.right, 0,
                    new int[]{0xff0d1822, 0xcf0d1822, stream ? 0x200a1420 : 0x770a1420, 0x200a1420},
                    new float[]{0, .33f, .76f, 1}, Shader.TileMode.CLAMP);
            fade = new LinearGradient(0, image.top, 0, image.bottom,
                    new int[]{0x560a101b, 0x090d151f, 0x350d151f, 0xff0d151f},
                    new float[]{0, .23f, .48f, 1}, Shader.TileMode.CLAMP);
        }

        @Override public void draw(Canvas canvas) {
            if (frame.isEmpty()) return;
            int save = canvas.save();
            canvas.clipPath(clip);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xff0d151f);
            paint.setAlpha(alpha);
            canvas.drawRect(frame, paint);
            if (skyline != null) {
                paint.setAlpha(stream ? alpha : (int)(alpha * .67f));
                canvas.drawBitmap(skyline, null, image, paint);
                paint.setAlpha(alpha);
                paint.setShader(shade);
                canvas.drawRect(frame, paint);
                paint.setShader(fade);
                canvas.drawRect(frame, paint);
                paint.setShader(null);
            }
            canvas.restoreToCount(save);
            paint.setColor(0xff294049);
            paint.setAlpha(alpha);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            canvas.drawRoundRect(frame, radius, radius, paint);
        }

        @Override public void setAlpha(int value) { alpha = value; invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
