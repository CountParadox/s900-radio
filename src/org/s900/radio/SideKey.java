package org.s900.radio;

/**
 * Turns the side key's chattering signals into press and release. This phone reports a false release shortly after a
 * press and restores it about 100 ms later, and it can lose the real release altogether. So a release must last
 * wait ms, and a press with no release before it means one was lost: that always stops transmitting.
 */
final class SideKey {
    static final int SETTLE = 500, QUICK = 250;
    /** How long a release must last. A key that chatters gets the long wait from then on. */
    int wait = SETTLE;
    private boolean on, upPending, ignore; boolean missed;
    boolean held() { return on; }
    boolean waiting() { return upPending; }
    /** 1 to start sending, -1 to stop, 0 for no change. */
    int down() {
        missed = false;
        if (upPending) { upPending = false; wait = SETTLE; return 0; }
        if (ignore) return 0;
        if (on) { on = false; ignore = missed = true; return -1; }
        on = true; return 1;
    }
    int up() { missed = false; if (on || ignore) upPending = true; return 0; }
    /** Call wait ms after the last up() with nothing since. */
    int settled() { if (!upPending) return 0; upPending = ignore = false; if (!on) return 0; on = false; return -1; }
}
