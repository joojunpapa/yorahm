package com.yorahm.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The few icons the app draws (send, stop, attach, copy as symbols, 2026-12-02). Drawn here instead of adding the
 * Material icons library — a dependency for four shapes. 24×24 grid; Icon() tints them.
 */
object SctIcons {
    val Send: ImageVector = icon("send") {
        // a paper plane pointing right, as in Telegram and KakaoTalk; the notch reads as its fold
        moveTo(3f, 20f); lineTo(21.5f, 12f); lineTo(3f, 4f); lineTo(3f, 10.2f); lineTo(14f, 12f); lineTo(3f, 13.8f); close()
    }

    val Stop: ImageVector = icon("stop") { moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 17f); lineTo(7f, 17f); close() }

    val Plus: ImageVector = icon("plus") {
        moveTo(11f, 5f); lineTo(13f, 5f); lineTo(13f, 11f); lineTo(19f, 11f); lineTo(19f, 13f); lineTo(13f, 13f)
        lineTo(13f, 19f); lineTo(11f, 19f); lineTo(11f, 13f); lineTo(5f, 13f); lineTo(5f, 11f); lineTo(11f, 11f); close()
    }

    /** Two overlapping sheets. */
    val Copy: ImageVector = outline("copy") {
        moveTo(9f, 7f); lineTo(9f, 4f); lineTo(20f, 4f); lineTo(20f, 15f); lineTo(16f, 15f)
        moveTo(4f, 8f); lineTo(15f, 8f); lineTo(15f, 20f); lineTo(4f, 20f); close()
    }

    val Check: ImageVector = outline("check") { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19f, 7f) }

    /** D149: to the newest — a chevron down. */
    val Down: ImageVector = outline("down") { moveTo(6f, 9f); lineTo(12f, 15f); lineTo(18f, 9f) }

    // D151: the header, list and attach menu buttons as icons, like the other buttons.
    val Back: ImageVector = outline("back") { moveTo(19f, 12f); lineTo(5f, 12f); moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) }

    /** Three dots in a row: more. */
    val More: ImageVector = icon("more") { for (x in listOf(6f, 12f, 18f)) dot(x, 12f, 1.7f) }

    /** Eight teeth round a hole. */
    val Gear: ImageVector = outline("gear") {
        val teeth = 8
        for (i in 0 until teeth * 4) {
            val a = Math.toRadians(i * 360.0 / (teeth * 4) - 90)
            val r = if (i % 4 == 1 || i % 4 == 2) 9.5f else 7f
            val x = 12f + r * Math.cos(a).toFloat()
            val y = 12f + r * Math.sin(a).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
        dot(12f, 12f, 2.8f)
    }

    /** A frame with a hill and a sun. */
    val Photo: ImageVector = outline("photo") {
        moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
        moveTo(4f, 16f); lineTo(9f, 11f); lineTo(14f, 16f); moveTo(13f, 15f); lineTo(15.5f, 12.5f); lineTo(20f, 17f)
        dot(15.5f, 8.8f, 1.4f)
    }

    /** A sheet with its corner folded. */
    val File: ImageVector = outline("file") {
        moveTo(6f, 3f); lineTo(14f, 3f); lineTo(19f, 8f); lineTo(19f, 21f); lineTo(6f, 21f); close()
        moveTo(14f, 3f); lineTo(14f, 8f); lineTo(19f, 8f)
    }

    private fun PathBuilder.dot(x: Float, y: Float, r: Float) {
        moveTo(x - r, y)
        arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = 2 * r, dy1 = 0f)
        arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = -2 * r, dy1 = 0f)
        close()
    }

    private fun icon(name: String, draw: PathBuilder.() -> Unit) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .apply { path(fill = SolidColor(Color.Black), pathBuilder = draw) }.build()

    private fun outline(name: String, draw: PathBuilder.() -> Unit) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .apply {
            path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round, pathBuilder = draw)
        }.build()
}
