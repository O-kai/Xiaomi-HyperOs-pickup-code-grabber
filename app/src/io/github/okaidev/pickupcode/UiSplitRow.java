package io.github.okaidev.pickupcode;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/**
 * 两端行布局：左槽贴左、右槽贴右；只有宽度放不下时右槽整体换行靠右
 * （P2-5 拆分：从 UiKit.SplitRow 独立出来，UiKit.SplitRow 继承它保持旧 API）。
 */
public class UiSplitRow extends ViewGroup {
        private final int gapY;

        public UiSplitRow(Context ctx) {
            this(ctx, 0);
        }

        public UiSplitRow(Context ctx, int gapY) {
            super(ctx);
            this.gapY = gapY;
        }

        @Override
        protected ViewGroup.LayoutParams generateDefaultLayoutParams() {
            return new MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int children = getChildCount();
            if (children == 0) { setMeasuredDimension(0, 0); return; }
            View left = getChildAt(0);
            View right = children > 1 ? getChildAt(1) : null;
            measureChild(left, widthMeasureSpec, heightMeasureSpec);
            int lw = left.getMeasuredWidth() + leftMargin(left) + rightMargin(left);
            int lh = left.getMeasuredHeight();
            int rw = 0, rh = 0;
            if (right != null) {
                measureChild(right, widthMeasureSpec, heightMeasureSpec);
                rw = right.getMeasuredWidth() + leftMargin(right) + rightMargin(right);
                rh = right.getMeasuredHeight();
            }
            int mode = MeasureSpec.getMode(widthMeasureSpec);
            int size = MeasureSpec.getSize(widthMeasureSpec);
            int limit = mode == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE : size - getPaddingLeft() - getPaddingRight();
            boolean fits = lw + rw <= limit;
            int w = Math.max(lw, rw) + getPaddingLeft() + getPaddingRight();
            int h = fits ? Math.max(lh, rh) : lh + gapY + rh;
            h = h + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(resolveSize(w, widthMeasureSpec),
                    resolveSize(h, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int contentW = (r - l) - getPaddingLeft() - getPaddingRight();
            if (getChildCount() == 0) return;
            View left = getChildAt(0);
            View right = getChildCount() > 1 ? getChildAt(1) : null;
            int lw = left.getMeasuredWidth() + leftMargin(left) + rightMargin(left);
            int lh = left.getMeasuredHeight();
            int rw = 0, rh = 0;
            if (right != null) {
                rw = right.getMeasuredWidth() + leftMargin(right) + rightMargin(right);
                rh = right.getMeasuredHeight();
            }
            boolean fits = lw + rw <= contentW;
            int lx = getPaddingLeft() + leftMargin(left);
            int ly = getPaddingTop() + (fits ? Math.max(0, (Math.max(lh, rh) - lh) / 2) : 0);
            left.layout(lx, ly, lx + left.getMeasuredWidth(), ly + lh);
            if (right == null) return;
            int ry;
            if (fits) {
                int rx = getPaddingLeft() + contentW - rw + leftMargin(right);
                ry = getPaddingTop() + Math.max(0, (Math.max(lh, rh) - rh) / 2);
                right.layout(rx, ry, rx + right.getMeasuredWidth(), ry + rh);
            } else {
                int rx = getPaddingLeft() + contentW - rw + leftMargin(right);
                ry = getPaddingTop() + lh + gapY;
                right.layout(rx, ry, rx + right.getMeasuredWidth(), ry + rh);
            }
        }

        private static int leftMargin(View c) {
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            return lp instanceof MarginLayoutParams ? ((MarginLayoutParams) lp).leftMargin : 0;
        }

        private static int rightMargin(View c) {
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            return lp instanceof MarginLayoutParams ? ((MarginLayoutParams) lp).rightMargin : 0;
        }
    }
