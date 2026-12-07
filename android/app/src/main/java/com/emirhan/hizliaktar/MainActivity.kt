package com.emirhan.hizliaktar

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import kotlin.concurrent.thread
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        Hub.init(applicationContext)
        handleIntent(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Palette.Blue, secondary = Palette.Cyan)) {
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    MainScreen(this)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        HizliService.start(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Galeriden "Paylaş → HızlıAktar" ile gelen dosyalar. */
    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { addUris(listOf(it)) }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { addUris(it) }
        }
    }

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        thread(isDaemon = true) {
            val items = uris.mapNotNull { resolve(it) }
            runOnUiThread {
                items.forEach { n -> if (Hub.selected.none { it.uri == n.uri }) Hub.selected.add(n) }
            }
        }
    }

    private fun resolve(uri: Uri): SendItem? = try {
        var name: String? = null
        var size = -1L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0) name = c.getString(ni)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        if (size < 0) {
            size = 0
            contentResolver.openInputStream(uri)?.use { ins ->
                val b = ByteArray(1 shl 16)
                while (true) {
                    val r = ins.read(b)
                    if (r < 0) break
                    size += r
                }
            }
        }
        SendItem(uri, name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "dosya", size)
    } catch (e: Exception) {
        null
    }
}

private fun fileEmoji(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp" -> "🖼️"
        "mp4", "mov", "mkv", "avi", "webm", "3gp" -> "🎬"
        "mp3", "m4a", "wav", "ogg", "flac", "aac", "opus" -> "🎵"
        "pdf" -> "📕"
        "zip", "rar", "7z" -> "🗜️"
        "apk" -> "📦"
        else -> "📄"
    }
}

@Composable
fun MainScreen(act: MainActivity) {
    val ctx = LocalContext.current
    val peersMap by Hub.discovery.peers.collectAsState()
    val transfers by Hub.transfers.collectAsState()
    val offer by Hub.pendingOffer.collectAsState()
    val offlineState by OfflineLink.state.collectAsState()
    val offlineConnected by OfflineLink.connected.collectAsState()
    var paired by remember { mutableStateOf(Prefs.pairedPc) }
    var tick by remember { mutableIntStateOf(0) }
    var showIp by remember { mutableStateOf(false) }
    var showName by remember { mutableStateOf(false) }
    var myName by remember { mutableStateOf(Prefs.deviceName) }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            tick++
        }
    }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { act.addUris(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { act.addUris(it) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val txt = r.contents
        if (txt != null) {
            val pc = PairedPc.fromQr(txt)
            if (pc == null) {
                toast("Bu bir HızlıAktar QR kodu değil")
            } else {
                Prefs.pairedPc = pc
                Prefs.trust(pc.id)
                paired = pc
                toast("Eşleşti: ${pc.name}")
            }
        }
    }
    val offlinePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        paired?.let { OfflineLink.connect(ctx, it) }
    }

    val peers = peersMap.values.sortedBy { it.name.lowercase() }
    val hasFiles = Hub.selected.isNotEmpty()

    LiquidBackground {
        LazyColumn(
            Modifier.fillMaxSize().safeDrawingPadding(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ── Başlık ──
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(46.dp)
                            .background(Brush.linearGradient(listOf(Palette.Cyan, Palette.Blue, Palette.Purple)), CircleShape)
                            .border(1.dp, glassEdge(), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Text("⇅", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("HızlıAktar", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text("Gelenler: İndirilenler › HizliAktar", fontSize = 12.sp, color = Palette.Sub)
                    }
                    LiquidButton("📱 $myName", small = true) { showName = true }
                }
            }

            // ── Yakındaki cihazlar (radar) ──
            item {
                GlassCard {
                    Text(
                        if (hasFiles) "Göndermek için cihaza dokun" else "Yakındaki cihazlar",
                        fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
                    )
                    Text(
                        if (hasFiles) "${Hub.selected.size} dosya hazır · ${fmtSize(Hub.selected.sumOf { it.size })}"
                        else "Önce aşağıdan ne göndereceğini seç",
                        fontSize = 13.sp, color = Palette.Sub,
                    )
                    Radar(peers, hasFiles) { p ->
                        if (!hasFiles) {
                            toast("Önce gönderilecek dosyaları seç")
                        } else {
                            Hub.sendTo(p, Hub.selected.toList())
                            Hub.selected.clear()
                            toast("Gönderiliyor → ${p.name}")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        LiquidButton("Bulamadın mı? IP ile ekle", small = true) { showIp = true }
                    }
                }
            }

            // ── Dosya seçimi ──
            item {
                GlassCard {
                    Text("Ne göndereceksin?", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LiquidButton("🖼️  Foto / Video", Modifier.weight(1f), accent = Palette.Blue) {
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                        LiquidButton("📁  Dosya", Modifier.weight(1f), accent = Palette.Purple) {
                            filePicker.launch(arrayOf("*/*"))
                        }
                    }
                    if (hasFiles) {
                        Spacer(Modifier.height(12.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(Hub.selected.toList(), key = { it.uri.toString() }) { item ->
                                FileChip(item) { Hub.selected.remove(item) }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${Hub.selected.size} dosya · ${fmtSize(Hub.selected.sumOf { it.size })}",
                                Modifier.weight(1f), fontSize = 13.sp, color = Palette.Sub,
                            )
                            LiquidButton("Temizle", small = true) { Hub.selected.clear() }
                        }
                    }
                }
            }

            // ── Aktarımlar ──
            if (transfers.isNotEmpty()) {
                item {
                    GlassCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Aktarımlar", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                            if (transfers.any { it.finished }) {
                                LiquidButton("Bitenleri temizle", small = true) { Hub.clearFinished() }
                            }
                        }
                        if (tick < 0) Text("")
                        transfers.forEach { t -> TransferRow(t) }
                    }
                }
            }

            // ── İnternetsiz bağlantı ──
            item {
                GlassCard {
                    Text("📡 İnternetsiz bağlantı", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                    Spacer(Modifier.height(4.dp))
                    val pc = paired
                    if (pc == null) {
                        Text(
                            "Aynı Wi-Fi'da değilken de gönderebilmek için PC'yle bir kere eşleş: PC'de \"Telefonu eşleştir\" de, çıkan QR'ı okut.",
                            fontSize = 13.sp, color = Palette.Sub,
                        )
                        Spacer(Modifier.height(12.dp))
                        LiquidButton("📷  PC ile eşleştir (QR okut)", Modifier.fillMaxWidth(), accent = Palette.Blue) {
                            scanner.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("PC ekranındaki QR kodu okut")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        }
                    } else {
                        Text("Eşli PC: ${pc.name}", fontSize = 14.sp)
                        Text(
                            "Wi-Fi Direct ile doğrudan PC'ye bağlanır, internetin açık kalır.",
                            fontSize = 13.sp, color = Palette.Sub,
                        )
                        if (offlineState.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                offlineState, fontSize = 13.sp,
                                color = if (offlineConnected) Palette.Green else Palette.Cyan,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!OfflineLink.isActive) {
                                LiquidButton("⚡ Bağlan", Modifier.weight(1f), accent = Palette.Green) {
                                    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
                                    else Manifest.permission.ACCESS_FINE_LOCATION
                                    offlinePerm.launch(arrayOf(perm))
                                }
                            } else {
                                LiquidButton("Bağlantıyı kes", Modifier.weight(1f)) { OfflineLink.disconnect(ctx) }
                            }
                            LiquidButton("Eşleşmeyi sil", small = true) {
                                OfflineLink.disconnect(ctx)
                                Prefs.pairedPc = null
                                paired = null
                            }
                        }
                    }
                }
            }
        }
    }

    offer?.let { OfferDialog(it) }

    if (showIp) {
        var ip by remember { mutableStateOf("") }
        GlassDialog(onDismiss = { showIp = false }) {
            Text("IP ile cihaz ekle", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("PC uygulamasının üstünde yazan IP adresini gir.", fontSize = 13.sp, color = Palette.Sub)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = ip, onValueChange = { ip = it }, singleLine = true, placeholder = { Text("192.168.1.20") })
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidButton("Vazgeç", Modifier.weight(1f)) { showIp = false }
                LiquidButton("Ekle", Modifier.weight(1f), accent = Palette.Blue) {
                    val target = ip.trim()
                    showIp = false
                    thread(isDaemon = true) {
                        val p = Hub.discovery.probe(target)
                        act.runOnUiThread { toast(if (p != null) "Eklendi: ${p.name}" else "Bulunamadı: $target") }
                    }
                }
            }
        }
    }

    if (showName) {
        var n by remember { mutableStateOf(myName) }
        GlassDialog(onDismiss = { showName = false }) {
            Text("Cihaz adı", fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text("Diğer cihazlarda bu isimle görünürsün.", fontSize = 13.sp, color = Palette.Sub)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = n, onValueChange = { n = it }, singleLine = true)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LiquidButton("Vazgeç", Modifier.weight(1f)) { showName = false }
                LiquidButton("Kaydet", Modifier.weight(1f), accent = Palette.Blue) {
                    Prefs.deviceName = n
                    myName = Prefs.deviceName
                    showName = false
                }
            }
        }
    }
}

/** AirDrop tarzı radar: ortada sen, etrafında yakındaki cihazlar baloncuk olarak. */
@Composable
fun Radar(peers: List<Peer>, hasFiles: Boolean, onPeer: (Peer) -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(300.dp),
        contentAlignment = Alignment.Center,
    ) {
        val box = min(maxWidth.value, 300f)
        PulseRings(Modifier.size(box.dp))
        // Ortada bu telefon
        Box(
            Modifier
                .size(64.dp)
                .background(Brush.linearGradient(listOf(Palette.Cyan.copy(alpha = 0.9f), Palette.Blue)), CircleShape)
                .border(1.dp, glassEdge(), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("📱", fontSize = 28.sp) }

        if (peers.isEmpty()) {
            Text(
                "Aranıyor…",
                Modifier.offset(y = 56.dp),
                fontSize = 13.sp, color = Palette.Sub,
            )
        }
        val r = box / 2f - 48f
        peers.forEachIndexed { i, p ->
            val angle = Math.toRadians(-90.0 + i * (360.0 / peers.size))
            val x = (cos(angle) * r).toFloat()
            val y = (sin(angle) * r).toFloat()
            PeerBubble(p, i, hasFiles, Modifier.offset(x = x.dp, y = y.dp)) { onPeer(p) }
        }
    }
}

@Composable
fun PeerBubble(p: Peer, index: Int, highlight: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val t = rememberInfiniteTransition(label = "bob$index")
    val bob by t.animateFloat(
        -3f, 3f,
        infiniteRepeatable(tween(1800 + index * 230, easing = LinearEasing), RepeatMode.Reverse),
        label = "b",
    )
    Column(
        modifier.offset(y = bob.dp).width(96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(72.dp)
                .liquidClick(CircleShape, onClick = onClick)
                .background(
                    if (highlight) Brush.linearGradient(listOf(Palette.Blue.copy(alpha = 0.75f), Palette.Purple.copy(alpha = 0.55f)))
                    else glassFill(strong = true)
                )
                .border(1.dp, glassEdge(), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text(if (p.os == "windows") "💻" else "📱", fontSize = 30.sp) }
        Spacer(Modifier.height(4.dp))
        Text(
            p.name, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun FileChip(item: SendItem, onRemove: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .background(glassFill(strong = true), shape)
            .border(1.dp, glassEdge(), shape)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(fileEmoji(item.name), fontSize = 16.sp)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.width(110.dp)) {
            Text(item.name, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(fmtSize(item.size), fontSize = 11.sp, color = Palette.Sub)
        }
        Box(
            Modifier.size(30.dp).liquidClick(CircleShape, onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Text("✕", fontSize = 13.sp, color = Palette.Sub) }
    }
}

@Composable
fun TransferRow(t: Transfer) {
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(40.dp)
                .background(glassFill(strong = true), CircleShape)
                .border(1.dp, glassEdge(), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (t.incoming) "↓" else "↑", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                color = if (t.incoming) Palette.Cyan else Palette.Purple,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${if (t.incoming) "Gelen" else "Giden"} · ${t.peerName}",
                fontWeight = FontWeight.Medium, fontSize = 14.sp,
            )
            Spacer(Modifier.height(6.dp))
            when {
                !t.finished -> {
                    LiquidProgress(t.fraction)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        t.status ?: "%${(t.fraction * 100).toInt()} · ${fmtSize(t.doneBytes)} / ${fmtSize(t.total)} · ${fmtSpeed(t.speed())}",
                        fontSize = 12.sp, color = Palette.Sub,
                    )
                }
                t.success -> Text(
                    "✓ ${t.count} dosya · ${fmtSize(t.total)} · ort. ${fmtSpeed(t.speed())}",
                    fontSize = 12.sp, color = Palette.Green,
                )
                else -> Text("✗ ${t.error ?: "Hata"}", fontSize = 12.sp, color = Palette.Red)
            }
        }
    }
}

@Composable
fun GlassDialog(onDismiss: () -> Unit, dismissable: Boolean = true, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = { if (dismissable) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable),
    ) {
        val shape = RoundedCornerShape(30.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .background(Palette.Dialog, shape)
                .background(glassFill(), shape)
                .border(1.dp, glassEdge(), shape)
                .padding(22.dp),
        ) {
            CompositionLocalProvider(LocalContentColor provides Color.White) { content() }
        }
    }
}

@Composable
fun OfferDialog(o: IncomingOffer) {
    var always by remember(o) { mutableStateOf(false) }
    GlassDialog(onDismiss = {}, dismissable = false) {
        Text("📥", fontSize = 36.sp)
        Spacer(Modifier.height(6.dp))
        Text("${o.senderName} dosya göndermek istiyor", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text("${o.files.size} dosya · ${fmtSize(o.total)}", fontSize = 13.sp, color = Palette.Sub)
        Spacer(Modifier.height(10.dp))
        o.files.take(5).forEach {
            Text(
                "${fileEmoji(it.first)}  ${it.first}",
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
            )
        }
        if (o.files.size > 5) Text("… ve ${o.files.size - 5} dosya daha", fontSize = 12.sp, color = Palette.Sub)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = always, onCheckedChange = { always = it },
                colors = CheckboxDefaults.colors(checkedColor = Palette.Blue, uncheckedColor = Palette.Sub),
            )
            Text("Bu cihazdan hep otomatik kabul et", fontSize = 13.sp)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LiquidButton("Reddet", Modifier.weight(1f)) { Hub.decide(o, false, false) }
            LiquidButton("Kabul et", Modifier.weight(1f), accent = Palette.Green) { Hub.decide(o, true, always) }
        }
    }
}
