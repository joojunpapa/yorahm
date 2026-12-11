package com.yorahm.core.input

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AttachmentsTest {
    @Test
    fun `paths go in after what is typed, in the order picked`() {
        assertEquals("look at these a.jpg b.jpg c.jpg", Attachments.draftWith("  look at these ", listOf("a.jpg", "b.jpg", "c.jpg")))
        assertEquals("a.jpg b.jpg", Attachments.draftWith("", listOf("a.jpg", "b.jpg")))
        assertEquals("words", Attachments.draftWith("words", emptyList()))
    }

    @Test
    fun `all in - nothing to say`() {
        assertNull(Attachments.report(picked = 3, uploaded = 3, tooLarge = 0))
    }

    @Test
    fun `a single file says it plainly`() {
        assertEquals(UploadReport.OneTooLarge, Attachments.report(1, 0, 1))
        assertEquals(UploadReport.OneFailed, Attachments.report(1, 0, 0))
        assertNull(Attachments.report(1, 1, 0))
    }

    @Test
    fun `some left out - says which kind and how many went in`() {
        assertEquals(UploadReport.Some(overLimit = 0, tooLarge = 1, failed = 0, uploaded = 2), Attachments.report(3, 2, 1))
        assertEquals(UploadReport.Some(overLimit = 0, tooLarge = 0, failed = 2, uploaded = 1), Attachments.report(3, 1, 0))
        assertEquals(UploadReport.Some(overLimit = 0, tooLarge = 1, failed = 1, uploaded = 0), Attachments.report(2, 0, 1))
    }

    @Test
    fun `more files than one message takes - the first ten go in, the rest are counted`() {
        assertEquals(UploadReport.Some(overLimit = 2, tooLarge = 0, failed = 0, uploaded = 10), Attachments.report(picked = 12, uploaded = 10, tooLarge = 0, overLimit = 2))
    }

    @Test
    fun `same names from different folders do not overwrite each other`() {
        assertEquals(listOf("a.txt", "a-2.txt", "b.txt", "a-3.txt"), Attachments.uniqueNames(listOf("a.txt", "a.txt", "b.txt", "a.txt")))
        assertEquals(listOf("Makefile", "Makefile-2", ".env", ".env-2"), Attachments.uniqueNames(listOf("Makefile", "Makefile", ".env", ".env")))
        assertEquals(listOf("a-2.txt", "a.txt", "a-2-2.txt"), Attachments.uniqueNames(listOf("a-2.txt", "a.txt", "a-2.txt")))
    }
}
