package com.shreyas.jarvis;

/** The green timer in the status bar already says 00:00 while it is still ringing (seen on 31 Dec 2026: JARVIS talked 5 seconds too early). This decides when somebody has really picked up. */
class RingTimer {
    static final int UNKNOWN = 0, STANDS = 1, RUNS = 2;       // what the timer does while it rings; learned once by looking at the call page
    static final int WAIT = 0, UP = 1, LOOK = 2;
    int kind, max = -1;
    boolean looked = false;

    RingTimer(int kind) { this.kind = kind; }

    static int secs(String t) {
        if (t == null || !t.contains(":")) return -1;
        int v = 0;
        for (String x : t.split(":")) v = v * 60 + Integer.parseInt(x.trim());
        return v;
    }

    /** v = seconds on the timer, -1 = none; away = ms since the home page came */
    int step(int v, long away) {
        if (v < 0) return WAIT;
        if (v < max) return UP;                                   // it started again: picked up
        max = v;
        if (v < 1) return WAIT;
        if (kind == UNKNOWN && away / 1000.0 - v > 2.5) kind = STANDS;      // it stood at 00:00 and began just now: picked up
        if (kind == STANDS) return UP;
        if (kind == UNKNOWN) return LOOK;
        if (!looked && away > 9000) return LOOK;                  // picked up in the very first second would look the same
        return WAIT;
    }

    /** the call page was looked at: does it show the running time? */
    int seen(boolean clock) {
        if (kind == RUNS) looked = true;
        if (kind == UNKNOWN && !clock) kind = RUNS;              // picked up at once teaches nothing
        return clock ? UP : WAIT;
    }
}
