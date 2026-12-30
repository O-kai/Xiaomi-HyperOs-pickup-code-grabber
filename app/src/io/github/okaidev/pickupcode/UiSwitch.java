package io.github.okaidev.pickupcode;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 胶囊开关的绘制与交互（P2-5 拆分：从 UiKit.Switch 独立出来）。
 * 公开 API、尺寸、动画、无障碍行为与拆分前完全一致；回调由 UiKit.Switch 转发。
 */
public class UiSwitch extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF track = new RectF();
        private final UiKit.Palette palette;
        private boolean checked;
        private float anim;              // 0=关 1=开（用于旋钮动画）
        private ValueAnimator va;

        public UiSwitch(Context ctx, UiKit.Palette p, boolean checked) {
            super(ctx);
            this.palette = p;
            this.checked = checked;
            this.anim = checked ? 1f : 0f;
            setClickable(true);
            setFocusable(true);
            // 旋钮阴影需要软件层；必须在构造期设置——onDraw 里调用会触发反复重绘
            setLayerType(LAYER_TYPE_SOFTWARE, null);
        }

        public boolean isChecked() { return checked; }

        public void setChecked(boolean v) { setChecked(v, true); }

        public void setChecked(boolean v, boolean notify) {
            if (checked == v) { invalidate(); return; }
            checked = v;
            if (va != null) va.cancel();
            va = ValueAnimator.ofFloat(anim, v ? 1f : 0f);
            va.setDuration(160);
            va.addUpdateListener(a -> { anim = (float) a.getAnimatedValue(); invalidate(); });
            va.start();
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
            if (notify) onCheckedChanged(v);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(
                    resolveSizeAndState(Math.max(getSuggestedMinimumWidth(), UiKit.dp(getContext(), 52)), w, 0),
                    resolveSizeAndState(Math.max(getSuggestedMinimumHeight(), UiKit.dp(getContext(), 31)), h, 0));
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            track.set(0, 0, w, h);
            boolean dark = UiKit.isDark(getContext());
            paint.setColor(checked ? palette.accent : (dark ? palette.track : 0xFFE5DDD3));
            cv.drawRoundRect(track, h / 2, h / 2, paint);
            float r = h / 2 - UiKit.dp(getContext(), 2);
            float cx = UiKit.dp(getContext(), 2) + r + anim * (w - 2 * UiKit.dp(getContext(), 2) - 2 * r);
            paint.setColor(dark ? 0xFFF2F3F5 : 0xFFFFFFFF);
            paint.setShadowLayer(UiKit.dp(getContext(), 1.5f), 0, UiKit.dp(getContext(), 0.6f), 0x33000000);
            cv.drawCircle(cx, h / 2, r, paint);
            paint.clearShadowLayer();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            // View handles touch slop, pressed/cancel states and keyboard/touch click dispatch.
            // An ACTION_MOVE inside touch slop is still a tap; do not reject every MOVE.
            return super.onTouchEvent(e);
        }

        @Override
        public boolean performClick() {
            // Accessibility ACTION_CLICK, keyboard and row clicks use the same entry point.
            // Toggling here (not also on ACTION_UP) guarantees exactly one change per click.
            if (!isEnabled() || !isClickable()) return false;
            setChecked(!checked);
            super.performClick();
            return true;
        }

        @Override
        public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
            // View's default ACTION_CLICK can report handled even if performClick is rejected.
            if (action == AccessibilityNodeInfo.ACTION_CLICK && (!isEnabled() || !isClickable())) {
                return false;
            }
            return super.performAccessibilityAction(action, arguments);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return "android.widget.Switch";
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(getAccessibilityClassName());
            info.setCheckable(true);
            info.setChecked(checked);
        }

        @Override
        public void onInitializeAccessibilityEvent(AccessibilityEvent event) {
            super.onInitializeAccessibilityEvent(event);
            event.setClassName(getAccessibilityClassName());
            event.setChecked(checked);
        }

        /** 状态变化回调（子类 UiKit.Switch 用它转给 OnToggle 监听）。 */
        protected void onCheckedChanged(boolean checked) { }
}
