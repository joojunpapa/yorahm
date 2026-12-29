package com.yorahm.watch

import com.yorahm.ssh.Address
import com.yorahm.ssh.SshHost
import kotlinx.coroutines.flow.StateFlow

/**
 * The background machine as the way in to the others (D180): what cannot be reached from where the phone is, is reached from there. It is used whenever that
 * machine is linked, so in front; in the background no other one is wanted, except for what is still on its way to it (D268).
 */
class Middle(val machine: SshHost, val state: StateFlow<State>) {
    sealed interface State {
        /** It is being dialled for the first time from here: worth waiting for. */
        data object Coming : State

        /** Not there, and nobody can say when. */
        data object Away : State

        /** Linked, at this address. Another object with each new link: who had to do without it tries again. */
        class There(val at: Address) : State
    }
}
