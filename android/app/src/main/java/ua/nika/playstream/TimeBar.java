package ua.nika.playstream;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;

import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;

/**
 * Версія 10: смужка перемотки над кнопками керування. Малює, скільки минуло і скільки триває.
 * Для скрінрідера це повзунок: стан читається як «3 хв 20 с з 10 хв», дії «вперед/назад» перемотують на крок з налаштувань.
 * Малюється сама (не SeekBar), тому щосекундне оновлення не створює подій для скрінрідера.
 */
final class TimeBar extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private long pos, dur;
    private boolean dragging;
    private long dragPos;

    TimeBar(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        ViewCompat.setAccessibilityDelegate(this, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.SeekBar");
                info.setContentDescription(L.t("Перемотка"));
                info.setStateDescription(spokenText());
                if (dur > 0) {
                    info.setRangeInfo(AccessibilityNodeInfoCompat.RangeInfoCompat.obtain(
                            AccessibilityNodeInfoCompat.RangeInfoCompat.RANGE_TYPE_INT, 0f, dur / 1000f, shown() / 1000f));
                    info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_FORWARD);
                    info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SCROLL_BACKWARD);
                    info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SET_PROGRESS);
                }
            }

            @Override
            public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (dur > 0) {
                    if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD) {
                        Engine.step(getContext(), 1);
                        said();
                        return true;
                    }
                    if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD) {
                        Engine.step(getContext(), -1);
                        said();
                        return true;
                    }
                    if (action == AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_SET_PROGRESS.getId() && args != null) {
                        float v = args.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE, -1f);
                        if (v >= 0) {
                            Engine.seekToMs((long) (v * 1000));
                            said();
                            return true;
                        }
                    }
                }
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    private void said() {
        postDelayed(() -> announceForAccessibility(spokenText()), 250);
    }

    private long shown() {
        return dragging ? dragPos : pos;
    }

    String spokenText() {
        if (dur <= 0 && pos <= 0) return L.t("Нічого не грає");
        return Item.spoken(shown() / 1000) + (dur > 0 ? " " + L.t("з") + " " + Item.spoken(dur / 1000) : "");
    }

    void set(long posMs, long durMs) {
        if (dragging) return;
        if (posMs == pos && durMs == dur) return;
        pos = posMs;
        dur = durMs;
        invalidate();
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s / 60) % 60, x = s % 60;
        return h > 0 ? String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, x)
                : String.format(java.util.Locale.US, "%d:%02d", m, x);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float pad = 8 * dp, y = h / 2f, th = 4 * dp;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF555555);
        c.drawRoundRect(pad, y - th / 2, w - pad, y + th / 2, th / 2, th / 2, paint);
        float f = dur > 0 ? Math.min(1f, Math.max(0f, shown() / (float) dur)) : 0f;
        float x = pad + (w - 2 * pad) * f;
        paint.setColor(0xFF4FC3F7);
        c.drawRoundRect(pad, y - th / 2, x, y + th / 2, th / 2, th / 2, paint);
        paint.setColor(0xFFFFFFFF);
        c.drawCircle(x, y, 7 * dp, paint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (dur <= 0) return super.onTouchEvent(e);
        float pad = 8 * dp;
        float f = Math.min(1f, Math.max(0f, (e.getX() - pad) / Math.max(1f, getWidth() - 2 * pad)));
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                dragging = true;
                dragPos = (long) (f * dur);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                dragPos = (long) (f * dur);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                dragPos = (long) (f * dur);
                dragging = false;
                Engine.seekToMs(dragPos);
                pos = dragPos;
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                invalidate();
                return true;
            default:
                return true;
        }
    }
}
