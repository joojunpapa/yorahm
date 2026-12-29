package com.yorahm.watch

import com.yorahm.core.hc.ApprovalScreen
import com.yorahm.core.hc.QuestionScreen
import com.yorahm.core.hc.TerminalScreen
import com.yorahm.core.transcript.Prompt
import com.yorahm.watch.SessionControl.Menu

/**
 * What the phone shows for a dialog that is answered from the terminal's screen. [dialog] = which one it was read from
 * ([TerminalScreen]), to go with the answer.
 */
sealed interface DialogView {
    val dialog: String? get() = null

    /** The number of the dialog's row for the person's own words (D173); null when it takes none. */
    val words: String? get() = null

    /** The screen is still being read: only that it waits. */
    data object Reading : DialogView

    data class Ask(val screen: QuestionScreen.Ask, override val dialog: String) : DialogView {
        override val words get() = screen.other.key
    }

    data class Review(val screen: QuestionScreen.Review, override val dialog: String) : DialogView

    /** A plan or a permission, by the terminal's own choices (D253, D279). */
    data class Approval(val screen: ApprovalScreen, override val dialog: String) : DialogView {
        override val words get() = screen.other?.key
    }

    /**
     * No buttons for it: the terminal's own text over the key pad, as for a menu (D127). [several] = a question that takes
     * several answers.
     */
    data class Keys(val menu: Menu, val several: Boolean = false) : DialogView {
        override val dialog get() = menu.dialog
    }
}

/**
 * Turns the screens read while [prompt] waits into what to show. A dialog the app cannot read must not end as a line
 * saying that it waits, with no way to answer (D252: every question of Claude Code 2.1.352 did): after [MISSES] screens
 * without one it understands, the terminal's text and the key pad take its place. A permission has Allow and Deny meanwhile, and keeps them then:
 * they need no screen here ([DialogView.Reading]).
 */
class DialogReads(private val prompt: Prompt) {
    var view: DialogView = DialogView.Reading
        private set
    private var misses = 0
    private var refused = false

    /**
     * What [view] shows is what stood there after the last key: false from a key until the next screen, while the card
     * still shows the step before (a second tap on it answered the next question unseen).
     */
    var current = true
        private set

    /**
     * Nothing to show yet: the dialog is still drawing, or — opened from an alert — its machine still connecting; or what
     * shows is from before the last key, the machine being out of reach since. Read on until there is, however long that
     * takes: keys without the dialog over them would answer it unseen.
     */
    val more: Boolean get() = !current || view == DialogView.Reading && (misses < MISSES || !simple)

    /** Allow and Deny do for it, as long as they have not been refused. */
    private val simple get() = prompt is Prompt.Permission && !refused

    /** [screen] null = it could not be read. */
    fun read(screen: TerminalScreen?): DialogView {
        val seen = screen?.let(::understood)
        if (seen != null) misses = 0 else if (screen != null) misses++
        view = when {
            seen != null -> seen
            screen != null && misses >= MISSES && !simple -> DialogView.Keys(Menu.of(screen, open = true))
            view is DialogView.Keys -> view // the machine is out of reach for a moment: the last text stays
            else -> DialogView.Reading
        }
        if (screen != null) current = true
        return view
    }

    /** A key or an answer went in, or was refused: what stands there has to be read again. */
    fun again() {
        current = false
    }

    /**
     * Allow or Deny was refused over this [screen] (why = not-yes, menu): what stands there is what there is to choose
     * from. What could not be read then shows its next screen at once.
     */
    fun refused(screen: TerminalScreen): DialogView {
        misses = MISSES
        refused = true
        return read(screen)
    }

    private fun understood(screen: TerminalScreen): DialogView? =
        if (prompt !is Prompt.Question) ApprovalScreen.parse(screen.text, plan = prompt is Prompt.Plan)?.takeIf(::belongs)?.let { DialogView.Approval(it, screen.dialog) }
        else when (val question = QuestionScreen.parse(screen.text)) {
            is QuestionScreen.Ask -> DialogView.Ask(question, screen.dialog)
            is QuestionScreen.Review -> DialogView.Review(question, screen.dialog)
            QuestionScreen.Unsupported -> DialogView.Keys(Menu.of(screen, open = true), several = true)
            null -> null
        }

    /** Its choices say yes to what stands over them, so that has to be this request, and all of it (D181). What has been refused is shown as it is. */
    private fun belongs(shown: ApprovalScreen): Boolean = refused || when (prompt) {
        is Prompt.Permission -> shown.asks && !shown.cut && shown.isFor(prompt.what)
        is Prompt.Untold -> shown.asks && !shown.cut
        else -> true
    }

    companion object {
        /** Screens that came back without a dialog the app understands; one or two are the dialog still drawing. */
        const val MISSES = 3

        /** Between two tries. */
        const val PAUSE_MS = 1_500L

        /** After a key the terminal draws the next step; a screen read sooner may still be the one before. */
        const val DRAW_MS = 400L
    }
}
