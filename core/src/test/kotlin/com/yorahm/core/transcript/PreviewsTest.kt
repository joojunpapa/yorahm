package com.yorahm.core.transcript

import kotlin.test.Test
import kotlin.test.assertEquals

class PreviewsTest {
    @Test
    fun `kinds by extension, any case`() {
        assertEquals(FileKind.IMAGE, Previews.kindOf("/home/u/sct-files/x/사진.JPG"))
        assertEquals(FileKind.VIDEO, Previews.kindOf("clip.mov"))
        assertEquals(FileKind.OTHER, Previews.kindOf("notes.md"))
        assertEquals(FileKind.OTHER, Previews.kindOf("Makefile"))
    }

    @Test
    fun `plans - a camera photo tries its EXIF thumbnail first, big files are never fetched whole on sight (D113)`() {
        val mb = 1024L * 1024
        assertEquals(listOf(PreviewStep.Exif(Previews.EXIF_BYTES), PreviewStep.Whole), Previews.plan("a.jpg", 3 * mb))
        assertEquals(listOf(PreviewStep.Exif(Previews.EXIF_BYTES)), Previews.plan("a.jpeg", 12 * mb))
        assertEquals(listOf(PreviewStep.Whole), Previews.plan("screen.png", 2 * mb))
        assertEquals(emptyList(), Previews.plan("screen.png", 9 * mb))
        assertEquals(listOf(PreviewStep.Frame(Previews.FRAME_BUDGET)), Previews.plan("clip.mp4", 400 * mb))
        assertEquals(emptyList(), Previews.plan("report.pdf", 1 * mb))
    }
}
