package com.yorahm.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * D151: the one place for text sizes, corner shapes and spacing — the screens name a role, never a number (a ledger
 * check fails on a raw .sp or RoundedCornerShape(n) anywhere else). Before this, eleven text sizes and eight corner
 * radii were scattered over the files, so every screen was a little different. Values follow what the chat apps we
 * compared share (Orca, Paseo, ChatGPT, Gemini, Claude — log 2026-12-04): body 15–16 with ~1.45 line height.
 */
object SctType {
    /** A whole screen's name (Settings). */
    val page = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    /** Dialog titles. */
    val title = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    /** The conversation's name in its header. */
    val head = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** What is read: messages and answers. */
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    /** A list row's title, buttons, menu items, fields. */
    val row = TextStyle(fontSize = 15.sp, lineHeight = 20.sp)
    /** Second lines, status lines, chips. */
    val sub = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    /** Times, counts, small notes. */
    val meta = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)
    /** Badges and the tightest labels. */
    val tiny = TextStyle(fontSize = 11.sp, lineHeight = 14.sp)
    val code = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace)
    /** Code blocks and tool output: more columns on a phone. */
    val codeSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
    /** A terminal's own printout (menus, /context): its columns must fit. */
    val codeDense = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace)
    /** Markdown headings in an answer. */
    val heading1 = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
    val heading2 = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val heading3 = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** A glyph used as a button (←). */
    val glyph = TextStyle(fontSize = 20.sp, lineHeight = 24.sp)
}

/** Corners by what the shape is for (Orca's roles): something to tap, something holding content, something floating. */
object Corner {
    val mark = RoundedCornerShape(4.dp)
    val control = RoundedCornerShape(12.dp)
    val surface = RoundedCornerShape(16.dp)
    val floating = RoundedCornerShape(24.dp)
    val sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val pill = CircleShape
}

/** Spacing steps. Sizes of particular things (an icon, a button) stay where they are used. */
object Gap {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
}
