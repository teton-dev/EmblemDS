package io.github.zakuro.android;

import android.view.MotionEvent;

/**
 * The back gesture on the bottom screen of a dual-screen device: a swipe inward from the left or right edge. Where the
 * system has a back gesture there, it takes the touch and sends Back to the bottom screen's own app, not the game; the
 * cancelled touch is then taken as the gesture. Feed it a view's touches; it says which ones belong to the gesture and calls
 * {@code fire} once when the swipe is long enough.
 */
final class EdgeSwipe {
    private final float edge, travel;
    private final Runnable fire;
    private boolean tracking, fired;
    private float startX, startY;
    private int side;

    EdgeSwipe(float density, Runnable fire) {
        this.edge = 24 * density; this.travel = 64 * density; this.fire = fire;
    }

    /** True when the event is part of an edge swipe (even after it fired, until the finger lifts): the view should not use it. */
    boolean onTouch(MotionEvent e, int width) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                tracking = fired = false;
                if (e.getX() <= edge || e.getX() >= width - edge) {
                    tracking = true; startX = e.getX(); startY = e.getY(); side = e.getX() <= edge ? 1 : -1;
                }
                return tracking;
            case MotionEvent.ACTION_MOVE:
                if (tracking && !fired) {
                    float dx = (e.getX() - startX) * side, dy = Math.abs(e.getY() - startY);
                    if (dx >= travel && dx > dy) { fired = true; fire.run(); }
                }
                return tracking;
            case MotionEvent.ACTION_CANCEL: {
                // the system's own back gesture took the touch (it then sends Back to another window): that is this gesture
                boolean mine = tracking;
                if (tracking && !fired) { fired = true; fire.run(); }
                tracking = false;
                return mine;
            }
            case MotionEvent.ACTION_UP: {
                boolean mine = tracking;
                tracking = false;
                return mine;
            }
            default:
                return tracking;
        }
    }
}
