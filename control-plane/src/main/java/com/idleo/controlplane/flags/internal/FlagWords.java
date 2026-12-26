package com.idleo.controlplane.flags.internal;

import com.idleo.controlplane.Flag;

/**
 * What happened to a flag, in the words the Owners are told: "You turned Messages back on". Maintenance mode is the one
 * flag that runs while it's paused, so it's started and ended instead.
 */
final class FlagWords {

    private FlagWords() {}

    static String paused(String who, Flag flag) {
        return flag == Flag.MAINTENANCE ? who + " started maintenance mode" : who + " paused " + flag.title();
    }

    static String resumed(String who, Flag flag) {
        return who + " " + resumed(flag);
    }

    /** What was done, after whoever did it: the gated action's words. */
    static String resumed(Flag flag) {
        return flag == Flag.MAINTENANCE ? "ended maintenance mode" : "turned " + flag.title() + " back on";
    }

    /** Its time was up, so nobody did it. */
    static String resumedByItself(Flag flag) {
        return flag == Flag.MAINTENANCE
                ? "Maintenance mode ended by itself"
                : flag.title() + " turned back on automatically";
    }
}
