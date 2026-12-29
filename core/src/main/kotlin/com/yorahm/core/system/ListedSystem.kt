package com.yorahm.core.system

import com.yorahm.core.hc.HcMessage
import com.yorahm.core.hc.RemoteCommand
import com.yorahm.core.hc.RemotePython
import com.yorahm.core.hc.SessionSystem

/**
 * A session system that has no stream of its own, as all of them but hc: on its machine the helpers list its sessions once a second and tell
 * what has changed (system/stream.py), in whole records.
 */
open class ListedSystem(override val name: String, override val letter: String, override val adapter: Adapter, streamParts: List<String> = emptyList()) : SessionSystem {
    private val stream by lazy { RemotePython(ListedSystem::class.java, *RemotePython.COMMON, *(adapter.lists + streamParts).toTypedArray(), "stream.py") }

    override val full: String get() = RemoteCommand.untilStdinCloses(stream.command("all"))

    /** Every change of state, whether the sessions at work are to be shown or not: one that goes back to work takes its alert away. */
    override fun background(includeWorking: Boolean): String = RemoteCommand.untilStdinCloses(stream.command("back"))

    override fun parse(line: String): HcMessage = SessionLines.parse(line)
}
