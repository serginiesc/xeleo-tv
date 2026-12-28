package com.xeleo.tv;

import android.view.View;
import android.view.ViewGroup;

/** Focus helpers for the rows of cards and chips. */
final class Rows {

    private Rows() {}

    /**
     * ◀ on the first item and ▶ on the last stay put, instead of jumping to whatever row happens to lie in that
     * direction (the remote should never leave a row sideways).
     */
    static void fence(ViewGroup row) {
        View first = null, last = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!v.isFocusable()) continue;
            if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
            v.setNextFocusLeftId(View.NO_ID);
            v.setNextFocusRightId(View.NO_ID);
            if (first == null) first = v;
            last = v;
        }
        if (first == null) return;
        first.setNextFocusLeftId(first.getId());
        last.setNextFocusRightId(last.getId());
    }

    /**
     * ◀ ▶ go from each item in sight to the one next to it, and stop at the ends: for a row with gaps (a hidden
     * item), where the focus search could pick something else lying nearer in that direction.
     */
    static void chain(ViewGroup row) {
        View prev = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!v.isFocusable() || v.getVisibility() != View.VISIBLE) continue;
            if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
            v.setNextFocusLeftId(prev == null ? v.getId() : prev.getId());
            v.setNextFocusRightId(v.getId());
            if (prev != null) prev.setNextFocusRightId(v.getId());
            prev = v;
        }
    }
}
