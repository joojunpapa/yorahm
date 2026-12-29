package com.yorahm

import android.content.Context
import com.yorahm.core.system.Adapter
import com.yorahm.core.system.ListedSystem
import com.yorahm.core.system.SessionSystems
import java.io.File

/**
 * The session systems that the app knows, and where somebody has asked for it the small one of the contract's tests as well (core, small.py in
 * the test resources): it can do less than hc, and with it that can be looked at on the screen. Asked for by a file, before the app starts:
 *
 *     adb shell run-as com.yorahm touch files/small
 *
 * Not without that, because a debug build is also what people build for themselves, and each machine would be asked for it.
 */
internal fun knownSystems(context: Context): SessionSystems =
    if (!File(context.filesDir, "small").exists()) SessionSystems.KNOWN
    else SessionSystems(SessionSystems.KNOWN.all + ListedSystem("small", "s", Adapter("/contract/small.py")))
