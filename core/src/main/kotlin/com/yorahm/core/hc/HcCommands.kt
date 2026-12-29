package com.yorahm.core.hc

/**
 * The remote commands the app runs on each machine (run by the user's login shell over SSH).
 * They are hc protocol knowledge, so they live in core; the ssh module only carries the strings.
 */
object HcCommands {
    // Full path: ~/.local/bin is not on PATH for non-interactive ssh on some machines (measured 2026-11-28).
    const val HC = "\"\$HOME/.local/bin/hc\""

    /** While the app is in front: everything hc sends, heartbeats included (they carry the last seq — gap check). */
    val full: String = RemoteCommand.untilStdinCloses("$HC events --json")

    /**
     * In the background (D53): only what alerts need, filtered on the server so the phone's radio stays asleep.
     * Allowlist measured 2026-11-28 (D61): `turn` = every stop (blocked or done), plus session lifecycle. With the
     * working-sessions notification on (D15, default on — D56) the switch into working rides along too.
     */
    fun background(includeWorking: Boolean): String {
        val working = if (includeWorking) " or (.params.type==\"status\" and .params.data.status.state==\"working\")" else ""
        // The switch into blocked too: it carries the question (status.msg) for the alert text — rare, so cheap
        // (2026-12-02: the alert read only "Needs a look" on the phone).
        val blocked = " or (.params.type==\"status\" and .params.data.status.state==\"blocked\")"
        // The answer's end while background work still runs (D139): hc sends no turn for it, so without this the alert
        // would wait for that work to end — hours, for a shell set for the morning. endswith, not a regex: jq's regex
        // needs Oniguruma, which a jq build may lack; core's DisplayState decides the exact shape.
        val answered = " or (.params.type==\"status\" and (.params.data.status.msg // \"\" | endswith(\" still running\")))"
        // A new answer starting (working, no msg) too: between two answers that both end with background work left it is
        // the only sign the second one began — without it that one never rings and the first alert stays. About one event
        // a turn; the progress messages in between stay out.
        val started = " or (.params.type==\"status\" and .params.data.status.state==\"working\" and ((.params.data.status.msg // \"\") == \"\"))"
        // `missed` is hc's whole list again, in place of changes that it left out: an alert can be among them.
        val filter = "select((.method|not) or .method==\"missed\" or (.method==\"event\" and ((.params.type|IN(\"turn\",\"created\",\"finished\",\"removed\"))$blocked$answered$started$working)))"
        return RemoteCommand.untilStdinCloses("$HC events --json | jq --unbuffered -c '$filter'")
    }
}
