package com.anlandnext;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.util.AttributeSet;
import android.widget.ImageView;

/** ImageView clipped to a circle, used for container app icons. */
public final class CircleImageView extends ImageView {
    private final Path clip = new Path();

    public CircleImageView(Context c) {
        super(c);
        init();
    }

    public CircleImageView(Context c, AttributeSet attrs) {
        super(c, attrs);
        init();
    }

    private void init() {
        setClipToOutline(false);
        setScaleType(ScaleType.CENTER_CROP);
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        clip.reset();
        clip.addCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, Path.Direction.CW);
    }

    @Override protected void onDraw(Canvas canvas) {
        int save = canvas.save();
        canvas.clipPath(clip);
        super.onDraw(canvas);
        canvas.restoreToCount(save);
    }
}
