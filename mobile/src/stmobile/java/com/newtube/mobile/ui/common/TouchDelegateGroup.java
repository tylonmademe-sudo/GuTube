package com.newtube.mobile.ui.common;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;

import java.util.ArrayList;
import java.util.List;

/**
 * Coordinates multiple {@link TouchDelegate} targets hosted by a single ancestor {@link ViewGroup},
 * expanding targets smaller than a minimum hit size (e.g. 48dp) while clamping against sibling
 * bounds so adjacent touch rectangles never overlap.
 */
public final class TouchDelegateGroup extends TouchDelegate {
    private static final Rect EMPTY = new Rect();

    static final class Entry {
        final View target;
        final Rect origBounds = new Rect();
        final Rect bounds = new Rect();
        @Nullable TouchDelegate delegate;

        Entry(View target) {
            this.target = target;
        }
    }

    private final ViewGroup mHost;
    private final List<Entry> mEntries = new ArrayList<>();
    @Nullable private TouchDelegate mCurrentDelegate;

    public TouchDelegateGroup(@NonNull ViewGroup host) {
        super(EMPTY, host);
        mHost = host;
    }

    /**
     * Recomputes non-overlapping touch delegate bounds for all laid-out visible {@code targets}
     * inside {@code mHost}, expanding any target smaller than {@code minSizePx} up to
     * {@code minSizePx} without overlapping any sibling target.
     */
    public void updateTargets(int minSizePx, @NonNull View... targets) {
        mEntries.clear();
        mCurrentDelegate = null;

        int hostW = mHost.getWidth();
        int hostH = mHost.getHeight();
        if (hostW <= 0 || hostH <= 0) {
            return;
        }

        for (View target : targets) {
            if (target == null || target.getVisibility() != View.VISIBLE) {
                continue;
            }
            if (target.getWidth() <= 0 || target.getHeight() <= 0) {
                continue;
            }
            Entry entry = new Entry(target);
            if (!computeBoundsInHost(target, entry.origBounds)) {
                continue;
            }
            entry.bounds.set(entry.origBounds);
            expandToMinimum(entry.bounds, minSizePx, hostW, hostH);
            mEntries.add(entry);
        }

        resolveSiblingOverlaps(mEntries);

        for (Entry entry : mEntries) {
            if (entry.bounds.width() > entry.origBounds.width()
                    || entry.bounds.height() > entry.origBounds.height()) {
                entry.delegate = new TouchDelegate(new Rect(entry.bounds), entry.target);
            }
        }
    }

    public void clear() {
        mEntries.clear();
        mCurrentDelegate = null;
    }

    @VisibleForTesting
    @Nullable
    public Rect getBoundsFor(@NonNull View target) {
        for (Entry entry : mEntries) {
            if (entry.target == target) {
                return new Rect(entry.bounds);
            }
        }
        return null;
    }

    @Override
    public boolean onTouchEvent(@NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mCurrentDelegate = null;
                int x = (int) event.getX();
                int y = (int) event.getY();
                for (int i = 0; i < mEntries.size(); i++) {
                    Entry entry = mEntries.get(i);
                    if (entry.delegate == null || !isInteractive(entry.target)) {
                        continue;
                    }
                    if (entry.bounds.contains(x, y) && entry.delegate.onTouchEvent(event)) {
                        mCurrentDelegate = entry.delegate;
                        return true;
                    }
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                return mCurrentDelegate != null && mCurrentDelegate.onTouchEvent(event);
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                TouchDelegate active = mCurrentDelegate;
                mCurrentDelegate = null;
                return active != null && active.onTouchEvent(event);
            default:
                return mCurrentDelegate != null && mCurrentDelegate.onTouchEvent(event);
        }
    }

    private boolean computeBoundsInHost(View target, Rect out) {
        if (target == mHost) {
            return false;
        }
        out.set(0, 0, target.getWidth(), target.getHeight());
        try {
            mHost.offsetDescendantRectToMyCoords(target, out);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private boolean isInteractive(View v) {
        if (!v.isEnabled() || !v.isClickable()) {
            return false;
        }
        View current = v;
        while (current != null) {
            if (current.getVisibility() != View.VISIBLE) {
                return false;
            }
            if (current == mHost) {
                return true;
            }
            if (!(current.getParent() instanceof View)) {
                return false;
            }
            current = (View) current.getParent();
        }
        return false;
    }

    private static void expandToMinimum(Rect r, int minSizePx, int hostW, int hostH) {
        int dw = Math.max(0, minSizePx - r.width());
        int dh = Math.max(0, minSizePx - r.height());
        if (dw > 0) {
            int leftPad = dw / 2;
            int rightPad = dw - leftPad;
            r.left -= leftPad;
            r.right += rightPad;
        }
        if (dh > 0) {
            int topPad = dh / 2;
            int bottomPad = dh - topPad;
            r.top -= topPad;
            r.bottom += bottomPad;
        }
        r.intersect(0, 0, hostW, hostH);
    }

    private static void resolveSiblingOverlaps(List<Entry> entries) {
        int count = entries.size();
        for (int i = 0; i < count; i++) {
            Entry a = entries.get(i);
            for (int j = i + 1; j < count; j++) {
                Entry b = entries.get(j);
                if (!Rect.intersects(a.bounds, b.bounds)) {
                    continue;
                }
                // Split horizontally if their original X ranges are disjoint; otherwise vertically.
                if (a.origBounds.right <= b.origBounds.left) {
                    int midX = (a.origBounds.right + b.origBounds.left) / 2;
                    a.bounds.right = Math.min(a.bounds.right, midX);
                    b.bounds.left = Math.max(b.bounds.left, midX);
                } else if (b.origBounds.right <= a.origBounds.left) {
                    int midX = (b.origBounds.right + a.origBounds.left) / 2;
                    b.bounds.right = Math.min(b.bounds.right, midX);
                    a.bounds.left = Math.max(a.bounds.left, midX);
                } else if (a.origBounds.bottom <= b.origBounds.top) {
                    int midY = (a.origBounds.bottom + b.origBounds.top) / 2;
                    a.bounds.bottom = Math.min(a.bounds.bottom, midY);
                    b.bounds.top = Math.max(b.bounds.top, midY);
                } else if (b.origBounds.bottom <= a.origBounds.top) {
                    int midY = (b.origBounds.bottom + a.origBounds.top) / 2;
                    b.bounds.bottom = Math.min(b.bounds.bottom, midY);
                    a.bounds.top = Math.max(a.bounds.top, midY);
                }
            }
        }
    }
}
