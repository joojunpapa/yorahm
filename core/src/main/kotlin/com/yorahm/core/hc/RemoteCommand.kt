package com.yorahm.core.hc

/** For a command that goes on until the phone stops listening, whatever it runs. */
object RemoteCommand {
    /**
     * Closing the SSH channel does not stop a remote pipeline that is not writing — a filtered `hc events | jq`
     * stays alive until its next output. The stream runs in the background and `cat` waits for stdin EOF (sent on
     * close), then `kill 0` takes the whole process group down (measured 2026-11-28 on two machines).
     *
     * When the command ends by itself so does the stream. `cat` would wait on, and an hc that has been stopped look to the phone
     * like one that has nothing to tell. A shell of its own sees to that: not every login shell takes several commands together
     * into the background in the same words.
     */
    fun untilStdinCloses(command: String) = "sh -c ${quoted("$command; kill 0")} & cat >/dev/null; kill 0"

    /**
     * [command], and the end of every older one with the same [mark]. When the phone's address goes together with a network, the machine hears nothing of it: its
     * stream and its sshd wait for a phone that is linked again long since, two hours each time (24 December 2026: a hundred changes of networks left 607
     * programs behind). The phone makes the mark up, so nobody else has it.
     *
     * Ended is what sshd has started for such a command and nothing else (end_older.py): a file that is on its way over the connection from before goes on.
     * Without Python there all stays as it is.
     */
    fun newest(mark: String, command: String): String {
        require(MARK.matches(mark)) { "not one word: $mark" }
        return "${END_OLDER.command(mark)} & exec sh -c ${quoted(command)} $mark"
    }

    private val MARK = Regex("[A-Za-z0-9._-]{8,140}")
    private val END_OLDER = RemotePython(RemoteCommand::class.java, "end_older.py")

    /** [text] as one word for a shell. */
    internal fun quoted(text: String) = "'" + text.replace("'", "'\\''") + "'"
}
