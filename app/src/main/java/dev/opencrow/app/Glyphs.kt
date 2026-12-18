package dev.opencrow.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Small line icons drawn in code, matching the 1.5dp outlined style of the rest of the UI.
 * Used where the core icon set has nothing suitable (no emoji anywhere in the app).
 */

@Composable
fun FolderGlyph(color: Color, size: Dp = 18.dp) = Canvas(Modifier.size(size)) {
    val s = 1.5.dp.toPx()
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.08f, h * 0.22f)
        lineTo(w * 0.38f, h * 0.22f)
        lineTo(w * 0.48f, h * 0.32f)
        lineTo(w * 0.92f, h * 0.32f)
        lineTo(w * 0.92f, h * 0.82f)
        lineTo(w * 0.08f, h * 0.82f)
        close()
    }
    drawPath(p, color, style = Stroke(s, join = StrokeJoin.Round))
}

@Composable
fun FileGlyph(color: Color, size: Dp = 18.dp) = Canvas(Modifier.size(size)) {
    val s = 1.5.dp.toPx()
    val w = this.size.width; val h = this.size.height
    val p = Path().apply {
        moveTo(w * 0.22f, h * 0.1f)
        lineTo(w * 0.6f, h * 0.1f)
        lineTo(w * 0.8f, h * 0.3f)
        lineTo(w * 0.8f, h * 0.9f)
        lineTo(w * 0.22f, h * 0.9f)
        close()
        moveTo(w * 0.6f, h * 0.1f)
        lineTo(w * 0.6f, h * 0.3f)
        lineTo(w * 0.8f, h * 0.3f)
    }
    drawPath(p, color, style = Stroke(s, join = StrokeJoin.Round))
}

@Composable
fun BatteryGlyph(color: Color, size: Dp = 20.dp) = Canvas(Modifier.size(size)) {
    val s = 1.5.dp.toPx()
    val w = this.size.width; val h = this.size.height
    drawRoundRect(color, Offset(w * 0.3f, h * 0.16f), Size(w * 0.4f, h * 0.74f), CornerRadius(2.dp.toPx()), style = Stroke(s))
    drawLine(color, Offset(w * 0.42f, h * 0.08f), Offset(w * 0.58f, h * 0.08f), s)
    drawRect(color, Offset(w * 0.37f, h * 0.5f), Size(w * 0.26f, h * 0.33f))
}

/** Four-point spark, used for the model's thinking. */
@Composable
fun SparkGlyph(color: Color, size: Dp = 12.dp) = Canvas(Modifier.size(size)) {
    val w = this.size.width; val h = this.size.height
    val c = Offset(w / 2, h / 2)
    val p = Path().apply {
        moveTo(c.x, 0f)
        quadraticTo(c.x, c.y, w, c.y)
        quadraticTo(c.x, c.y, c.x, h)
        quadraticTo(c.x, c.y, 0f, c.y)
        quadraticTo(c.x, c.y, c.x, 0f)
        close()
    }
    drawPath(p, color)
}
