package org.s900.radio;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Relative signal bar. The module's number is not calibrated, so no S-units are claimed. */
final class MeterView extends View {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private int v = -1; private boolean on;
    MeterView(Context c) { super(c); }
    void set(int value, boolean receiving) { if (v == value && on == receiving) return; v = value; on = receiving; setContentDescription("Signal " + value); invalidate(); }
    @Override protected void onDraw(Canvas c) {
        int n = 24; float w = getWidth() / (float) n, g = w * .28f; int lit = v < 0 ? 0 : Math.max(0, Math.min(n, Math.round((v - 18) / 110f * n)));
        for (int i = 0; i < n; i++) { p.setColor(i < lit ? (on ? MainActivity.GREEN : MainActivity.AMBER) : MainActivity.LINE); c.drawRect(i * w, 0, (i + 1) * w - g, getHeight(), p); }
    }
}
