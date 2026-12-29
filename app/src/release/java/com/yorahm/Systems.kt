package com.yorahm

import android.content.Context
import com.yorahm.core.system.SessionSystems

/** The session systems that the app knows. A debug build can know one more, to be looked at. */
internal fun knownSystems(context: Context): SessionSystems = SessionSystems.KNOWN
