package com.emirhan.hizliaktar

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

object Palette {
    val BgTop = Color(0xFF070B1A)
    val BgBottom = Color(0xFF161C44)
    val Blue = Color(0xFF3D7BFF)
    val Purple = Color(0xFF9B5CFF)
    val Cyan = Color(0xFF22D3EE)
    val Green = Color(0xFF34D399)
    val Red = Color(0xFFFF6B6B)
    val Sub = Color.White.copy(alpha = 0.62f)
    val Dialog = Color(0xF0151A3A)
}

/** Yavaşça kayan renkli ışık lekeleri olan koyu arka plan. */
@Composable
fun LiquidBackground(content: @Composable BoxScope.() -> Unit) {
    val t = rememberInfiniteTransition(label = "bg")
    val p by t.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Reverse),
        label = "p",
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Palette.BgTop, Palette.BgBottom)))
            .drawBehind {
                val w = size.width
                val h = size.height
                fun blob(c: Color, x: Float, y: Float, r: Float) {
                    drawCircle(
                        Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(x, y), radius = r),
                        radius = r, center = Offset(x, y),
                    )
                }
                blob(Palette.Blue.copy(alpha = 0.50f), w * (0.10f + 0.25f * p), h * (0.10f + 0.05f * p), w * 0.80f)
                blob(Palette.Purple.copy(alpha = 0.42f), w * (0.95f - 0.25f * p), h * (0.42f + 0.10f * p), w * 0.75f)
                blob(Palette.Cyan.copy(alpha = 0.25f), w * (0.25f + 0.35f * p), h * (0.88f - 0.08f * p), w * 0.70f)
            },
        content = content,
    )
}

/**
 * Basınca saydam bir su damlası dokunulan yerden yayılır, öğe hafifçe içe göçüp jöle gibi geri zıplar.
 */
fun Modifier.liquidClick(shape: Shape, enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val scale = remember { Animatable(1f) }
    val dropR = remember { Animatable(0f) }
    val dropA = remember { Animatable(0f) }
    var center by remember { mutableStateOf(Offset.Zero) }
    this
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
        .clip(shape)
        .drawWithContent {
            drawContent()
            val a = dropA.value
            if (a > 0f) {
                val r = (dropR.value * size.maxDimension).coerceAtLeast(1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to Color.White.copy(alpha = 0.05f * a),
                        0.65f to Color.White.copy(alpha = 0.22f * a),
                        0.92f to Color.White.copy(alpha = 0.45f * a),
                        1.0f to Color.Transparent,
                        center = center, radius = r,
                    ),
                    radius = r, center = center,
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.5f * a),
                    radius = r * 0.97f, center = center,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
                // damlanın üstündeki parlak yansıma
                drawCircle(
                    color = Color.White.copy(alpha = 0.35f * a),
                    radius = r * 0.12f,
                    center = Offset(center.x - r * 0.35f, center.y - r * 0.35f),
                )
            }
        }
        .pointerInput(enabled) {
            detectTapGestures(
                onPress = { off ->
                    if (!enabled) return@detectTapGestures
                    center = off
                    scope.launch { scale.animateTo(0.93f, spring(dampingRatio = 0.6f, stiffness = 700f)) }
                    scope.launch {
                        dropA.snapTo(1f)
                        dropR.snapTo(0.05f)
                        dropR.animateTo(1.15f, tween(600, easing = FastOutSlowInEasing))
                    }
                    tryAwaitRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = 320f)) }
                    scope.launch { dropA.animateTo(0f, tween(520)) }
                },
                onTap = {
                    if (enabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onClick()
                    }
                },
            )
        }
}

fun glassFill(strong: Boolean = false): Brush = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = if (strong) 0.20f else 0.13f), Color.White.copy(alpha = if (strong) 0.08f else 0.045f))
)

fun glassEdge(): Brush = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.06f))
)

@Composable
fun GlassCard(modifier: Modifier = Modifier, corner: Dp = 28.dp, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(corner)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(glassFill())
            .border(1.dp, glassEdge(), shape)
            .padding(18.dp),
        content = content,
    )
}

@Composable
fun LiquidButton(
    text: String,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    small: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val bg = if (accent != null) {
        Brush.linearGradient(listOf(accent.copy(alpha = 0.95f), accent.copy(alpha = 0.55f)))
    } else glassFill(strong = true)
    Box(
        modifier
            .liquidClick(shape, onClick = onClick)
            .background(bg)
            .border(1.dp, glassEdge(), shape)
            .padding(horizontal = if (small) 14.dp else 18.dp, vertical = if (small) 9.dp else 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = if (small) 13.sp else 15.sp,
            maxLines = 1,
        )
    }
}

@Composable
fun LiquidProgress(fraction: Float, modifier: Modifier = Modifier) {
    val anim by animateFloatAsState(fraction.coerceIn(0f, 1f), label = "progress")
    Box(
        modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f)),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(anim)
                .clip(RoundedCornerShape(50))
                .background(Brush.horizontalGradient(listOf(Palette.Cyan, Palette.Blue, Palette.Purple))),
        )
    }
}

/** Ortadaki "bu cihaz" etrafında dalga dalga yayılan halkalar (radar). */
@Composable
fun PulseRings(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "pulse")
    val p by t.animateFloat(
        0f, 1f,
        infiniteRepeatable(tween(2600, easing = LinearEasing)),
        label = "p",
    )
    Canvas(modifier) {
        val maxR = size.minDimension / 2f
        for (i in 0 until 3) {
            val f = (p + i / 3f) % 1f
            drawCircle(
                color = Palette.Cyan.copy(alpha = (1f - f) * 0.35f),
                radius = maxR * (0.25f + 0.75f * f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}
