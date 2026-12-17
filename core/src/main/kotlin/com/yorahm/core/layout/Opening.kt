package com.yorahm.core.layout

/**
 * D238: what is open, kept apart for the phone and the desk (DeX, tablet). [phone] = the conversation the phone
 * shows; [asked] = a session someone asked to open (a notification tapped, a session just created), taken by
 * whichever screen is up. They used to be one value: the phone's conversation, saved when the screen grew wide,
 * reached the desk as a request, and the placement picker asked where to put a tab never opened there.
 */
data class Opening(val phone: String? = null, val asked: String? = null) {
    fun ask(address: String) = copy(asked = address)

    /** The phone shows [address] (null = the session list). */
    fun show(address: String?) = copy(phone = address)

    /** [address] ended: the phone, if showing it, goes back to the list. */
    fun closed(address: String) = if (phone == address) copy(phone = null) else this

    /** The phone is up: an asked session becomes its conversation. */
    fun onPhone() = if (asked == null) this else Opening(phone = asked)

    /** The desk is up: the phone's conversation is dropped, so the phone comes back to the list; [asked] waits for the desk. */
    fun onDesk() = copy(phone = null)

    /** The desk took [asked]. */
    fun taken() = copy(asked = null)
}
