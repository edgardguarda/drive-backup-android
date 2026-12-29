package com.seuapp.backup.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** O "G" abre 42 graus acima da barra. */
private const val START = -42f
private const val SWEEP = -(360f - 42f)

/** Desenha um G; [fraction] mostra só o começo do traço, e a barra aparece quando ele se completa. */
private fun DrawScope.drawG(radius: Float, stroke: Float, color: Color, bar: Float, fraction: Float = 1f) {
    if (fraction <= 0f) return
    val path = Path().apply {
        arcTo(Rect(center, radius), START, SWEEP * fraction.coerceIn(0.001f, 1f), forceMoveTo = true)
        if (fraction >= 1f) lineTo(center.x + radius * bar, center.y)
    }
    drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Logotipo: o arquivo dentro da sua proteção. */
@Composable
fun LogoMark(size: Dp, modifier: Modifier = Modifier, outer: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / 61f
        drawG(27 * unit, 7 * unit, outer, bar = 0.52f)
        drawG(14 * unit, 7 * unit, Brand.Tangerine, bar = 0.30f)
    }
}

/** O G do logotipo como medidor: fecha conforme os arquivos ficam guardados. */
@Composable
fun GuardGauge(fraction: Float, moving: Boolean, size: Dp, content: @Composable () -> Unit) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700), label = "guardado")
    val track = MaterialTheme.colorScheme.surfaceVariant
    val color = if (moving) Brand.Tangerine else MaterialTheme.colorScheme.primary
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val stroke = 18.dp.toPx()
            val radius = (this.size.minDimension - stroke) / 2
            drawG(radius, stroke, track, bar = 0.74f)
            drawG(radius, stroke, color, bar = 0.74f, fraction = if (fraction >= 1f) shown else shown.coerceAtMost(0.995f))
        }
        content()
    }
}
