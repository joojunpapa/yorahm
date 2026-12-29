package com.yorahm.watch

/** Both sides of each transfer are written together so a restart sees either side only once. */
data class DraftTransfer(val draft: String, val outgoing: Outbox.Left?) {
    fun begin(message: Outbox.Left) = DraftTransfer("", message)

    fun delivering() = copy(outgoing = outgoing?.copy(delivering = true))

    fun failed(currentDraft: String = draft): DraftTransfer {
        val words = outgoing?.words ?: return this
        return DraftTransfer(Outbox.back(words, currentDraft), null)
    }

    fun sent() = copy(outgoing = null)
}
