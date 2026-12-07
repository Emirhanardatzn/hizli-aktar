package com.emirhan.hizliaktar

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

// ───────────────────────── Renkler ─────────────────────────
// "Buğulu cam ve göl suyu": sakin sis grisi zemin, tek vurgu rengi göl mavisi.

@Immutable
data class HaColors(
    val bg: Color,
    val surface: Color,
    val surfaceHi: Color,
    val edge: Color,
    val ink: Color,
    val slate: Color,
    val lake: Color,
    val onLake: Color,
    val lakeSoft: Color,
    val moss: Color,
    val danger: Color,
    val track: Color,
    val drop: Color,
    val glass: Color,       // bulanıklık varken camın dolgusu
    val glassSolid: Color,  // Android 12 altı: bulanıklık yok, daha dolu buzlu cam
    val sheen: Float,       // üst kısımdaki ışık parlaması
    val rimHi: Color,
    val rimLo: Color,
    val shadow: Color,
    val wash1: Color,
    val wash2: Color,
)

val LightColors = HaColors(
    bg = Color(0xFFE7EDF0),
    surface = Color(0xFFF7FAFB),
    surfaceHi = Color(0xFFFFFFFF),
    edge = Color(0x1715232D),
    ink = Color(0xFF15232D),
    slate = Color(0xFF5B6B76),
    lake = Color(0xFF0B6F8F),
    onLake = Color(0xFFFFFFFF),
    lakeSoft = Color(0xFFD3E6EC),
    moss = Color(0xFF2E8A5F),
    danger = Color(0xFFC2413B),
    track = Color(0xFFD6E0E4),
    drop = Color(0xFF0B6F8F),
    glass = Color(0x8CF7FAFB),
    glassSolid = Color(0xE6F7FAFB),
    sheen = 0.45f,
    rimHi = Color(0xE6FFFFFF),
    rimLo = Color(0x2615232D),
    shadow = Color(0x3315232D),
    wash1 = Color(0x6684CFE3),
    wash2 = Color(0x40AFC3F2),
)

val DarkColors = HaColors(
    bg = Color(0xFF0F1920),
    surface = Color(0xFF16232B),
    surfaceHi = Color(0xFF1C2B34),
    edge = Color(0x1FFFFFFF),
    ink = Color(0xFFE7EEF1),
    slate = Color(0xFF93A4AE),
    lake = Color(0xFF4CB7D4),
    onLake = Color(0xFF06212B),
    lakeSoft = Color(0xFF173A47),
    moss = Color(0xFF52C38D),
    danger = Color(0xFFF0716A),
    track = Color(0xFF26363F),
    drop = Color(0xFFBFEAF5),
    glass = Color(0x8C1C2B34),
    glassSolid = Color(0xF01C2B34),
    sheen = 0.10f,
    rimHi = Color(0x4DFFFFFF),
    rimLo = Color(0x0FFFFFFF),
    shadow = Color(0x66000000),
    wash1 = Color(0x4D1E7A96),
    wash2 = Color(0x33344A8C),
)

val LocalHa = staticCompositionLocalOf { LightColors }
val Ha: HaColors @Composable get() = LocalHa.current

// ───────────────────────── Yazı ─────────────────────────

val Instrument = FontFamily(
    Font(R.font.instrument_regular, FontWeight.Normal),
    Font(R.font.instrument_medium, FontWeight.Medium),
    Font(R.font.instrument_semibold, FontWeight.SemiBold),
    Font(R.font.instrument_bold, FontWeight.Bold),
)

object Type {
    val title = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.6).sp)
    val heading = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.SemiBold, fontSize = 19.sp, lineHeight = 25.sp, letterSpacing = (-0.2).sp)
    val section = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
    val body = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 21.sp)
    val bodyStrong = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 21.sp)
    val caption = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp)
    val button = TextStyle(fontFamily = Instrument, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp)
}

// ───────────────────────── İkonlar ─────────────────────────
// Kendi çizimimiz: 24'lük ızgara, 1.8 kalınlık, yuvarlak uçlar.

private fun icon(name: String, vararg paths: String, width: Float = 1.8f): ImageVector {
    val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    paths.forEach {
        b.addPath(
            pathData = addPathNodes(it),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    return b.build()
}

object Icons {
    val Mark = icon("mark", "M8 19.5V5M4.5 8.5 8 5l3.5 3.5", "M16 4.5V19m-3.5-3.5L16 19l3.5-3.5", width = 2f)
    val Laptop = icon("laptop", "M5 6.5A1.5 1.5 0 0 1 6.5 5h11A1.5 1.5 0 0 1 19 6.5V15H5z", "M3 18.5h18")
    val Phone = icon("phone", "M8.5 3h7A1.5 1.5 0 0 1 17 4.5v15a1.5 1.5 0 0 1-1.5 1.5h-7A1.5 1.5 0 0 1 7 19.5v-15A1.5 1.5 0 0 1 8.5 3z", "M11 18h2")
    val Image = icon(
        "image",
        "M5.5 4h13A1.5 1.5 0 0 1 20 5.5v13a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18.5v-13A1.5 1.5 0 0 1 5.5 4z",
        "M4 16l4.5-4.5 4 4 2.5-2.5L20 18",
        "M14 8.5a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0",
    )
    val Video = icon("video", "M4.5 6.5h10A1.5 1.5 0 0 1 16 8v8a1.5 1.5 0 0 1-1.5 1.5h-10A1.5 1.5 0 0 1 3 16V8a1.5 1.5 0 0 1 1.5-1.5z", "M16 10.5l5-3v9l-5-3")
    val File = icon("file", "M7 3.5h6.5L18 8v11.5a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-15a1 1 0 0 1 1-1z", "M13.5 3.5V8H18")
    val Folder = icon("folder", "M3.5 7A1.5 1.5 0 0 1 5 5.5h4l2 2h8A1.5 1.5 0 0 1 20.5 9v8.5A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5z")
    val Close = icon("close", "M6.5 6.5l11 11", "M17.5 6.5l-11 11")
    val Check = icon("check", "M5 12.5l4.5 4.5L19 7.5", width = 2.2f)
    val Qr = icon("qr", "M4 4h6v6H4z", "M14 4h6v6h-6z", "M4 14h6v6H4z", "M14 14h2.5v2.5H14z", "M17.5 17.5H20V20h-2.5z")
    val History = icon("history", "M4.5 12a7.5 7.5 0 1 0 2.2-5.3", "M4.5 4.5v3h3", "M12 8v4.5l3 2")
    val Sliders = icon("sliders", "M4 7h9", "M17 7h3", "M4 17h3", "M11 17h9", "M15 5v4", "M9 15v4")
    val Download = icon("download", "M12 4v11", "M7.5 10.5 12 15l4.5-4.5", "M5 19.5h14")
    val Globe = icon(
        "globe",
        "M12 3.5a8.5 8.5 0 1 0 0 17a8.5 8.5 0 1 0 0-17z",
        "M3.5 12h17",
        "M12 3.5c2.5 2.3 3.5 5.2 3.5 8.5s-1 6.2-3.5 8.5c-2.5-2.3-3.5-5.2-3.5-8.5s1-6.2 3.5-8.5z",
    )
    val Plus = icon("plus", "M12 5v14", "M5 12h14")
    val Back = icon("back", "M14.5 6l-6 6 6 6")
    val Chevron = icon("chevron", "M9.5 6l6 6-6 6")
    val Signal = icon("signal", "M4.5 9.5a11 11 0 0 1 15 0", "M7.5 12.7a6.5 6.5 0 0 1 9 0", "M10.6 15.8a2 2 0 0 1 2.8 0")
    val Eye = icon("eye", "M2.5 12s3.5-6.5 9.5-6.5S21.5 12 21.5 12s-3.5 6.5-9.5 6.5S2.5 12 2.5 12z", "M9.5 12a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0")
    val ArrowDown = icon("adown", "M12 5v14", "M6.5 13.5 12 19l5.5-5.5")
    val ArrowUp = icon("aup", "M12 19V5", "M6.5 10.5 12 5l5.5 5.5")
    val Refresh = icon("refresh", "M19.5 12a7.5 7.5 0 1 1-2.2-5.3", "M19.5 4.5v3h-3")
    val Text = icon("text", "M5 6.5h14", "M5 11h14", "M5 15.5h9")
}

fun iconFor(name: String): ImageVector {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp" -> Icons.Image
        "mp4", "mov", "mkv", "avi", "webm", "3gp" -> Icons.Video
        else -> Icons.File
    }
}

// ───────────────────────── Damla efekti ─────────────────────────

/**
 * Basınca dokunulan yerden saydam bir su damlası yayılır: içi neredeyse şeffaf,
 * kenarında ince bir ışık halkası ve küçük bir parlama. Öğe hafifçe göçüp yaylanarak geri gelir.
 */
fun Modifier.liquidClick(
    shape: Shape,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    glass: Boolean = false,
    glassTint: Color? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val tint = LocalHa.current.drop
    val scale = remember { Animatable(1f) }
    val dropR = remember { Animatable(0f) }
    val dropA = remember { Animatable(0f) }
    var center by remember { mutableStateOf(Offset.Zero) }
    val click by rememberUpdatedState(onClick)
    val long by rememberUpdatedState(onLongClick)
    val en by rememberUpdatedState(enabled)
    val hasLong = onLongClick != null
    this
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
        .then(if (glass) Modifier.glassSurface(shape, glassTint) else Modifier)
        .clip(shape)
        .drawWithContent {
            drawContent()
            val a = dropA.value
            if (a > 0f) {
                val r = (dropR.value * (size.maxDimension * 0.58f + 12.dp.toPx())).coerceAtLeast(1f)
                // gövde: içi neredeyse şeffaf, kenara doğru ışığın kırıldığı koyu bir bant
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to tint.copy(alpha = 0.03f * a),
                        0.58f to tint.copy(alpha = 0.06f * a),
                        0.83f to tint.copy(alpha = 0.16f * a),
                        0.95f to tint.copy(alpha = 0.42f * a),
                        1.0f to Color.Transparent,
                        center = center, radius = r,
                    ),
                    radius = r, center = center,
                )
                // sol üstte ince parlak hilal
                drawArc(
                    color = Color.White.copy(alpha = 0.8f * a),
                    startAngle = 180f, sweepAngle = 95f, useCenter = false,
                    topLeft = Offset(center.x - r * 0.9f, center.y - r * 0.9f),
                    size = androidx.compose.ui.geometry.Size(r * 1.8f, r * 1.8f),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                // küçük parlama noktası
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f * a),
                    radius = (r * 0.08f).coerceIn(1.5.dp.toPx(), 5.dp.toPx()),
                    center = Offset(center.x - r * 0.45f, center.y - r * 0.5f),
                )
            }
        }
        .pointerInput(hasLong) {
            detectTapGestures(
                onPress = { off ->
                    if (!en) return@detectTapGestures
                    center = off
                    scope.launch { scale.animateTo(0.95f, spring(dampingRatio = 0.7f, stiffness = 800f)) }
                    scope.launch {
                        dropA.snapTo(1f)
                        dropR.snapTo(0.04f)
                        dropR.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
                    }
                    tryAwaitRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.38f, stiffness = 380f)) }
                    scope.launch { dropA.animateTo(0f, tween(560)) }
                },
                onLongPress = if (hasLong) {
                    {
                        if (en) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            long?.invoke()
                        }
                    }
                } else null,
                onTap = {
                    if (en) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        click()
                    }
                },
            )
        }
}

// ───────────────────────── Bileşenler ─────────────────────────

val CardShape = RoundedCornerShape(22.dp)
val ControlShape = RoundedCornerShape(16.dp)

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(Ha.surface)
            .border(1.dp, Ha.edge, CardShape),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Type.section, color = Ha.ink, modifier = Modifier.weight(1f))
        trailing()
    }
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val bg by animateColorAsState(if (enabled) Ha.lake else Ha.track, label = "pb")
    Row(
        modifier
            .height(52.dp)
            .liquidClick(ControlShape, enabled = enabled, onClick = onClick)
            .background(bg)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = if (enabled) Ha.onLake else Ha.slate, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = Type.button, color = if (enabled) Ha.onLake else Ha.slate, maxLines = 1)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, onClick: () -> Unit) {
    Row(
        modifier
            .height(44.dp)
            .liquidClick(ControlShape, onClick = onClick)
            .background(Ha.lakeSoft)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = Ha.lake, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, style = Type.button.copy(fontSize = 14.sp), color = Ha.lake, maxLines = 1)
    }
}

@Composable
fun TextAction(text: String, color: Color = Ha.lake, onClick: () -> Unit) {
    Box(
        Modifier
            .liquidClick(RoundedCornerShape(10.dp), onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) { Text(text, style = Type.button.copy(fontSize = 14.sp), color = color) }
}

@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .liquidClick(CircleShape, onClick = onClick)
            .background(Ha.surface)
            .border(1.dp, Ha.edge, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = Ha.ink, modifier = Modifier.size(21.dp)) }
}

@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit) {
    val x by animateDpAsState(if (checked) 22.dp else 2.dp, spring(dampingRatio = 0.55f, stiffness = 500f), label = "tg")
    val bg by animateColorAsState(if (checked) Ha.lake else Ha.track, label = "tgc")
    Box(
        Modifier
            .size(width = 50.dp, height = 30.dp)
            .liquidClick(RoundedCornerShape(50)) { onChange(!checked) }
            .background(bg),
    ) {
        Box(
            Modifier
                .offset(x = x, y = 2.dp)
                .size(26.dp)
                .background(Color.White, CircleShape),
        )
    }
}

@Composable
fun Progress(fraction: Float, modifier: Modifier = Modifier) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), label = "pr")
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(50))
            .background(Ha.track),
    ) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(f)
                .clip(RoundedCornerShape(50))
                .background(Ha.lake),
        )
    }
}

/** Cihaz avatarı: baş harf, köşesinde cihaz türü. */
@Composable
fun Avatar(name: String, os: String, selected: Boolean, size: Dp = 48.dp) {
    val bg by animateColorAsState(if (selected) Ha.lake else Ha.lakeSoft, label = "av")
    val fg = if (selected) Ha.onLake else Ha.lake
    Box(Modifier.size(size)) {
        Box(Modifier.size(size).background(bg, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) {
                Icon(Icons.Check, null, tint = fg, modifier = Modifier.size(size * 0.45f))
            } else {
                Text(
                    name.trim().take(1).uppercase(),
                    style = Type.heading.copy(fontSize = (size.value * 0.4f).sp),
                    color = fg,
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .offset(x = 2.dp, y = 2.dp)
                .size(size * 0.42f)
                .background(Ha.surfaceHi, CircleShape)
                .border(1.dp, Ha.edge, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(if (os == "windows") Icons.Laptop else Icons.Phone, null, tint = Ha.slate, modifier = Modifier.size(size * 0.26f))
        }
    }
}

@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val base = Modifier.fillMaxWidth()
    val m = if (onClick != null) base.liquidClick(RoundedCornerShape(0.dp), onLongClick = onLongClick, onClick = onClick) else base
    Row(m.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        leading()
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = Type.bodyStrong, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = Type.caption, color = Ha.slate, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
fun Divider() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(Ha.edge))
}

@Composable
fun ProvideHa(dark: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalHa provides if (dark) DarkColors else LightColors, content = content)
}


// ───────────────────────── Sıvı cam (Liquid Glass) ─────────────────────────
// Arkadaki içeriği bir katmana kaydedip camın altında bulanıklaştırarak çizer (Android 12+).
// Daha eski sürümlerde aynı cam, bulanıklık yerine daha dolu bir buzlu dolguyla görünür.

class Glass(val layer: androidx.compose.ui.graphics.layer.GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberGlass(): Glass {
    val l = androidx.compose.ui.graphics.rememberGraphicsLayer()
    return remember(l) { Glass(l) }
}

val LocalGlass = staticCompositionLocalOf<Glass?> { null }

/** Bu öğenin içeriği, üstündeki camların arkasında bulanık görünür. */
fun Modifier.glassSource(g: Glass): Modifier = this
    .onGloballyPositioned { g.origin = it.positionInRoot() }
    .drawWithContent {
        g.layer.record { this@drawWithContent.drawContent() }
        drawLayer(g.layer)
    }

val canBlur: Boolean get() = android.os.Build.VERSION.SDK_INT >= 31

/** Cam yüzey: arkası bulanık, üstü ışık parlamalı, kenarı ince parlak çizgili, altında yumuşak gölge. */
fun Modifier.glassSurface(shape: Shape, tint: Color? = null, elevation: Dp = 16.dp): Modifier = composed {
    val c = LocalHa.current
    val g = LocalGlass.current
    val blurLayer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    var pos by remember { mutableStateOf(Offset.Zero) }
    val blur = g != null && canBlur
    this
        .shadow(elevation, shape, clip = false, ambientColor = c.shadow, spotColor = c.shadow)
        .onGloballyPositioned { pos = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            if (blur) {
                val src = g!!
                blurLayer.renderEffect = androidx.compose.ui.graphics.BlurEffect(
                    28.dp.toPx(), 28.dp.toPx(), androidx.compose.ui.graphics.TileMode.Clamp,
                )
                val o = src.origin - pos
                blurLayer.record {
                    translate(o.x, o.y) { drawLayer(src.layer) }
                }
                drawLayer(blurLayer)
            }
            drawRect(if (blur) c.glass else c.glassSolid)
            if (tint != null) drawRect(tint)
            drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = c.sheen), 0.55f to Color.Transparent))
        }
        .border(
            1.dp,
            Brush.linearGradient(listOf(c.rimHi, c.rimLo, c.rimHi.copy(alpha = c.rimHi.alpha * 0.4f))),
            shape,
        )
}

/** Uygulamanın arka planı: sakin zemin üstünde, camın kıracağı yumuşak renk lekeleri. */
@Composable
fun Backdrop(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit) {
    val c = Ha
    Box(
        modifier
            .background(c.bg)
            .drawBehind {
                val w = size.width
                val h = size.height
                drawCircle(
                    Brush.radialGradient(listOf(c.wash1, Color.Transparent), center = Offset(w * 0.05f, h * 0.02f), radius = w * 0.95f),
                    radius = w * 0.95f, center = Offset(w * 0.05f, h * 0.02f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(c.wash2, Color.Transparent), center = Offset(w * 1.0f, h * 0.45f), radius = w * 0.8f),
                    radius = w * 0.8f, center = Offset(w * 1.0f, h * 0.45f),
                )
                drawCircle(
                    Brush.radialGradient(listOf(c.wash1.copy(alpha = c.wash1.alpha * 0.6f), Color.Transparent), center = Offset(w * 0.2f, h * 0.95f), radius = w * 0.7f),
                    radius = w * 0.7f, center = Offset(w * 0.2f, h * 0.95f),
                )
            },
        content = content,
    )
}

/** Cam düğme (kapsül). tint verilirse renkli cam olur. */
@Composable
fun GlassButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color? = null,
    enabled: Boolean = true,
    height: Dp = 50.dp,
    onClick: () -> Unit,
) {
    val c = Ha
    val fg = when {
        !enabled -> c.slate
        tint != null -> c.onLake
        else -> c.ink
    }
    Row(
        modifier
            .height(height)
            .liquidClick(RoundedCornerShape(50), enabled = enabled, glass = true, glassTint = if (enabled) tint else null, onClick = onClick)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = fg, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(9.dp))
        }
        Text(text, style = Type.button, color = fg, maxLines = 1)
    }
}

@Composable
fun GlassIconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, size: Dp = 46.dp, rotation: Float = 0f, onClick: () -> Unit) {
    Box(
        modifier
            .size(size)
            .liquidClick(CircleShape, glass = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon, description, tint = Ha.ink,
            modifier = Modifier.size(size * 0.46f).graphicsLayer { rotationZ = rotation },
        )
    }
}

/** Safari'deki gibi altta yüzen cam sekme çubuğu; seçili sekmenin altında kayan bir cam mercek. */
@Composable
fun GlassTabBar(tab: Int, onTab: (Int) -> Unit, modifier: Modifier = Modifier) {
    val items = listOf(Icons.Mark to "Gönder", Icons.History to "Geçmiş", Icons.Sliders to "Ayarlar")
    val shape = RoundedCornerShape(50)
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier
            .height(66.dp)
            .width(312.dp)
            .glassSurface(shape, elevation = 22.dp),
    ) {
        val w = maxWidth / items.size
        val x by animateDpAsState(w * tab, spring(dampingRatio = 0.68f, stiffness = 420f), label = "lens")
        Box(
            Modifier
                .offset(x = x)
                .width(w)
                .fillMaxHeight()
                .padding(6.dp)
                .background(Ha.lake.copy(alpha = 0.13f), shape)
                .border(1.dp, Ha.lake.copy(alpha = 0.16f), shape),
        )
        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { i, (ic, label) ->
                val on = i == tab
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(6.dp)
                        .liquidClick(shape) { onTab(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                ) {
                    Icon(ic, label, tint = if (on) Ha.lake else Ha.ink, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.height(2.dp))
                    Text(label, style = Type.caption.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold), color = if (on) Ha.lake else Ha.ink)
                }
            }
        }
    }
}
