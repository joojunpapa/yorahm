package com.yorahm.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MediaCacheRulesTest {
    @Test
    fun `same name from another folder or machine gets its own folder, the same file always the same`() {
        val a = MediaCacheRules.folderOf("server", "/home/user/a/photo.jpg")
        assertEquals(a, MediaCacheRules.folderOf("server", "/home/user/a/photo.jpg"))
        assertNotEquals(a, MediaCacheRules.folderOf("server", "/home/user/b/photo.jpg"))
        assertNotEquals(a, MediaCacheRules.folderOf("nas", "/home/user/a/photo.jpg"))
        assertTrue(a.matches(Regex("[0-9a-f]{24}")))
    }

    @Test
    fun `the name inside stays the file's own, without path characters`() {
        assertEquals("photo.jpg", MediaCacheRules.nameOf("/home/user/a/photo.jpg"))
        assertEquals("file", MediaCacheRules.nameOf("/home/user/a/"))
        assertEquals("file", MediaCacheRules.nameOf(".."))
    }

    @Test
    fun `a copy is shown again when its size matches, or when the machine cannot say`() {
        assertTrue(MediaCacheRules.reusable(1000, 1000))
        assertTrue(MediaCacheRules.reusable(1000, null))
        assertFalse(MediaCacheRules.reusable(1000, 1200)) // changed on the machine: fetch again
        assertFalse(MediaCacheRules.reusable(null, 1000))
    }
}
