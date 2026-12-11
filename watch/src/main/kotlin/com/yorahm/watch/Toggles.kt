package com.yorahm.watch

/**
 * The two switches (D55) and their defaults (D56 — this is the user's own app, both on). The app stores them;
 * the defaults live here so a test pins them.
 */
data class Toggles(
    /** Off: the service stops when the app goes to the background — no alerts. */
    val backgroundWatch: Boolean = true,
    /** Off: the ongoing notification says only "connected", without the working sessions. */
    val showWorking: Boolean = true,
)
