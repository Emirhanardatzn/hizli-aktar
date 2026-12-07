package com.emirhan.hizliaktar

import android.Manifest
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        Hub.init(applicationContext)
        handleIntent(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            ProvideHa(dark) {
                val c = Ha
                val scheme = if (dark) darkColorScheme(primary = c.lake, background = c.bg, surface = c.surface)
                else lightColorScheme(primary = c.lake, background = c.bg, surface = c.surface)
                MaterialTheme(colorScheme = scheme) { App(this) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Hub.onUiStart()
        if (ContextCompat.checkSelfPermission(this, offlinePermission()) == PackageManager.PERMISSION_GRANTED) DirectDiscovery.start(this)
    }

    override fun onStop() {
        super.onStop()
        DirectDiscovery.stop()
        Hub.onUiStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Başka uygulamadan "Paylaş → HızlıAktar": dosya, fotoğraf ya da link/yazı. */
    private fun handleIntent(i: Intent?) {
        when (i?.action) {
            Intent.ACTION_SEND -> {
                val u = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
                if (u != null) addUris(listOf(u))
                else i.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { Hub.pendingText.value = it.trim() }
            }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.let { addUris(it) }
        }
    }

    fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        thread(isDaemon = true) {
            val items = uris.mapNotNull { u ->
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                resolve(u)
            }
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

// ───────────────────────── Uygulama kabuğu ─────────────────────────

fun toast(ctx: android.content.Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

private fun offlinePermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

/** Yüzen çubukların altında içerik görünsün diye listeye eklenen alt boşluk. */
private val BottomRoom = 120.dp

@Composable
fun App(act: MainActivity) {
    var tab by remember { mutableIntStateOf(0) }
    var sharing by remember { mutableStateOf(false) }
    val offer by Hub.pendingOffer.collectAsState()
    val glass = rememberGlass()

    BackHandler(enabled = sharing || tab != 0) {
        if (sharing) {
            ShareServer.stop()
            sharing = false
        } else tab = 0
    }

    Box(Modifier.fillMaxSize()) {
            // Camların arkasında bulanık görünecek her şey
            Backdrop(Modifier.fillMaxSize().glassSource(glass)) {
                AnimatedContent(
                    targetState = if (sharing) 3 else tab,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
                    label = "screen",
                ) { s ->
                    when (s) {
                        0 -> HomeScreen(act, onShare = { sharing = true })
                        1 -> HistoryScreen(onResend = { tab = 0 })
                        2 -> SettingsScreen()
                        else -> ShareScreen(onBack = { ShareServer.stop(); sharing = false })
                    }
                }
                // Üstte durum çubuğunun altına kayan içerik için yumuşak geçiş
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 18.dp)
                        .background(Brush.verticalGradient(listOf(Ha.bg.copy(alpha = 0.92f), Ha.bg.copy(alpha = 0f)))),
                )
            }

            // Bulanık cam yalnızca içeriğin DIŞINDA yüzen öğelerde kullanılır (kendini çizmeye çalışmasın)
            AnimatedVisibility(
                !sharing,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 14.dp),
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
            ) {
                CompositionLocalProvider(LocalGlass provides glass) {
                    GlassTabBar(tab, { tab = it })
                }
            }
    }
    offer?.let { OfferDialog(it) }
    CrashReport()
}

/** Uygulama önceki açılışta çöktüyse sebebini gösterir (kopyalayıp gönderebilmek için). */
@Composable
fun CrashReport() {
    val ctx = LocalContext.current
    var report by remember { mutableStateOf(Crash.take(ctx)) }
    val r = report ?: return
    Sheet(onDismiss = { report = null }) {
        Text("Uygulama son açılışta kapandı", style = Type.heading, color = Ha.ink)
        Spacer(Modifier.height(6.dp))
        Text("Aşağıdaki hata kaydını kopyalayıp gönderirsen düzeltebilirim.", style = Type.caption, color = Ha.slate)
        Spacer(Modifier.height(12.dp))
        Text(r.take(900), style = Type.caption.copy(fontSize = 11.sp, lineHeight = 14.sp), color = Ha.ink, maxLines = 14, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Kapat", Modifier.weight(1f)) { report = null }
            PrimaryButton("Kopyala", Modifier.weight(1f)) {
                try {
                    ctx.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("HızlıAktar hata", r))
                    toast(ctx, "Kopyalandı")
                } catch (_: Exception) {}
                report = null
            }
        }
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.title, color = Ha.ink)
            if (subtitle != null) Text(subtitle, style = Type.caption, color = Ha.slate, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
private fun screenPadding(): PaddingValues {
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    return PaddingValues(start = 20.dp, end = 20.dp, top = top + 8.dp, bottom = BottomRoom + 30.dp)
}

// ───────────────────────── Gönder ─────────────────────────

@Composable
fun HomeScreen(act: MainActivity, onShare: () -> Unit) {
    val ctx = LocalContext.current
    val peersMap by Hub.discovery.peers.collectAsState()
    val scanning by Hub.discovery.scanning.collectAsState()
    val transfers by Hub.transfers.collectAsState()
    val pendingText by Hub.pendingText.collectAsState()
    val offlineState by OfflineLink.state.collectAsState()
    val offlineOn by OfflineLink.connected.collectAsState()
    val sel = remember { mutableStateListOf<String>() }
    var tick by remember { mutableIntStateOf(0) }
    var showIp by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    val paired = remember { Prefs.pairedPc }
    val directPeers by DirectDiscovery.peers.collectAsState()
    val directStatus by DirectDiscovery.status.collectAsState()
    var nearbyAllowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, offlinePermission()) == PackageManager.PERMISSION_GRANTED) }
    val nearPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        nearbyAllowed = allowed
        if (allowed) DirectDiscovery.start(ctx)
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            tick++
        }
    }
    LaunchedEffect(peersMap) { sel.retainAll { peersMap.containsKey(it) } }

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
    }
    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { act.addUris(it) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { act.addUris(it) }
    var pairedNow by remember { mutableStateOf(paired) }
    val offlinePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pairedNow?.let { OfflineLink.connect(ctx, it) }
    }
    val joinPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        pairedNow?.let { pc -> if (peersMap.values.none { it.id == pc.id }) OfflineLink.connect(ctx, pc, auto = true) }
    }
    val pairScanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val txt = r.contents ?: return@rememberLauncherForActivityResult
        val pc = PairedPc.fromQr(txt)
        if (pc == null) toast(ctx, "Bu bir HızlıAktar QR kodu değil")
        else {
            Prefs.pairedPc = pc
            Prefs.trust(pc.id, pc.name)
            pairedNow = pc
            thread(isDaemon = true) { pc.ips.any { Hub.discovery.probe(it, 1500)?.id == pc.id } }
            toast(ctx, "${pc.name} ile eşleştin. Artık kendiliğinden bağlanacak.")
            joinPerm.launch(arrayOf(offlinePermission()))
        }
    }
    // Eşleşmiş PC varsa ve izin yoksa bir kere iste (kendiliğinden bağlanabilmek için)
    LaunchedEffect(Unit) {
        if (paired != null && !Hub.hasP2pPermission()) joinPerm.launch(arrayOf(offlinePermission()))
    }

    val peers = peersMap.values.sortedBy { it.name.lowercase() }
    val hasContent = Hub.selected.isNotEmpty() || pendingText != null
    val spin = rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "a")

    fun send(list: List<Peer>) {
        if (!hasContent) {
            toast(ctx, "Önce ne göndereceğini seç")
            return
        }
        Hub.sendTo(list, Hub.selected.toList(), pendingText)
        Hub.selected.clear()
        Hub.pendingText.value = null
        sel.clear()
        toast(ctx, if (list.size == 1) "${list[0].name} cihazına gönderiliyor" else "${list.size} cihaza gönderiliyor")
    }

    fun toggle(id: String) {
        if (id in sel) sel.remove(id) else sel.add(id)
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = screenPadding(),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            item {
                ScreenTitle("HızlıAktar", "${Prefs.deviceName} olarak görünüyorsun") {
                    GlassIconButton(Icons.Refresh, "Yenile", rotation = if (scanning) angle else 0f) { Hub.refreshPeers() }
                }
            }

            item {
                Column {
                    SectionTitle("Ne göndereceksin?")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PickTile(Icons.Image, "Fotoğraf ve video", Modifier.weight(1f)) {
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                        PickTile(Icons.Folder, "Dosya", Modifier.weight(1f)) { filePicker.launch(arrayOf("*/*")) }
                        PickTile(Icons.Text, "Yazı veya link", Modifier.weight(1f)) { showText = true }
                    }
                    AnimatedVisibility(hasContent) {
                        Card(Modifier.padding(top = 12.dp)) {
                            if (Hub.selected.isNotEmpty()) {
                                LazyRow(
                                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(Hub.selected.toList(), key = { it.uri.toString() }) { item ->
                                        Thumb(item) { Hub.selected.remove(item) }
                                    }
                                }
                            }
                            pendingText?.let { t ->
                                Row(
                                    Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RoundIcon(if (isUrl(t)) Icons.Globe else Icons.Text, size = 34.dp)
                                    Text(
                                        t, style = Type.body, color = Ha.ink, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                                    )
                                    Box(
                                        Modifier.size(28.dp).liquidClick(CircleShape) { Hub.pendingText.value = null }.background(Ha.lakeSoft),
                                        contentAlignment = Alignment.Center,
                                    ) { Icon(Icons.Close, "Kaldır", tint = Ha.lake, modifier = Modifier.size(13.dp)) }
                                }
                            }
                            Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                val parts = buildList {
                                    if (Hub.selected.isNotEmpty()) add("${Hub.selected.size} dosya, ${fmtSize(Hub.selected.sumOf { it.size })}")
                                    if (pendingText != null) add(if (isUrl(pendingText!!)) "1 link" else "1 yazı")
                                }
                                Text(parts.joinToString(" ve "), style = Type.caption, color = Ha.slate, modifier = Modifier.weight(1f))
                                TextAction("Temizle") {
                                    Hub.selected.clear()
                                    Hub.pendingText.value = null
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column {
                    SectionTitle(if (scanning) "Yakındakiler aranıyor…" else "Yakındakiler") {
                        if (peers.size > 1) Text("Basılı tut: birden fazla seç", style = Type.caption, color = Ha.slate)
                    }
                    Card {
                        if (peers.isEmpty()) {
                            if (!nearbyAllowed) {
                                ListRow(title = "Yakındaki cihazları bul", subtitle = "Wi-Fi Direct ile bilgisayarları göster",
                                    leading = { RoundIcon(Icons.Signal) }, trailing = { Text("İzin ver", style = Type.button) },
                                    onClick = { nearPerm.launch(offlinePermission()) })
                            }
                            directPeers.forEach { candidate ->
                                ListRow(title = candidate.name,
                                    subtitle = if (candidate.marked) "HızlıAktar · Wi-Fi Direct" else "Wi-Fi Direct cihazı",
                                    leading = { RoundIcon(Icons.Signal) }, trailing = { Text("Bağlan", style = Type.button) },
                                    onClick = { OfflineLink.connectNearby(ctx, candidate) })
                            }
                            if (offlineState.isNotBlank() || directStatus.isNotBlank()) {
                                Text(offlineState.ifBlank { directStatus }, modifier = Modifier.padding(12.dp), style = Type.caption, color = Ha.slate)
                            }
                            if (directPeers.isEmpty()) Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 6.dp)) {
                                Text("Yakında kimse görünmüyor", style = Type.bodyStrong, color = Ha.ink)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Diğer cihazda HızlıAktar'ı aç. Aynı Wi-Fi'da olmanız ya da internetsiz bağlanman gerekiyor. Sağ üstteki yenile tuşu ağı da tarar.",
                                    style = Type.caption, color = Ha.slate,
                                )
                            }
                            Row(Modifier.padding(start = 8.dp, bottom = 8.dp)) { TextAction("IP adresiyle ekle") { showIp = true } }
                        }
                        if (pairedNow == null && peers.none { it.os == "windows" }) {
                            Divider()
                            ListRow(
                                title = "Bilgisayarın görünmüyor mu?",
                                subtitle = "Bilgisayardaki HızlıAktar'da \"Telefonu eşle\" kodunu bir kere okut. Sonra hangi Wi-Fi'da olursanız olun kendiliğinden bağlanır.",
                                leading = { RoundIcon(Icons.Signal) },
                                trailing = { Icon(Icons.Chevron, null, tint = Ha.slate, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    pairScanner.launch(
                                        ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                            .setPrompt("Bilgisayardaki eşleşme kodunu okut").setBeepEnabled(false).setOrientationLocked(false)
                                    )
                                },
                            )
                        }
                        peers.forEachIndexed { i, p ->
                            if (i > 0) Divider()
                            ListRow(
                                title = p.name,
                                subtitle = (if (p.os == "windows") "Windows bilgisayar" else "Android telefon") +
                                    if (Prefs.isTrusted(p.id)) ", cihazın" else "",
                                leading = { Avatar(p.name, p.os, p.id in sel) },
                                trailing = {
                                    if (sel.isEmpty() && hasContent) Text("Gönder", style = Type.button.copy(fontSize = 14.sp), color = Ha.lake)
                                },
                                onLongClick = { toggle(p.id) },
                                onClick = { if (sel.isNotEmpty()) toggle(p.id) else send(listOf(p)) },
                            )
                        }
                        val pp = pairedNow
                        if (pp != null && peers.none { it.id == pp.id }) {
                            Divider()
                            ListRow(
                                title = "${pp.name} ile doğrudan bağlan",
                                subtitle = offlineState.ifEmpty { "Aynı Wi-Fi'da değilseniz. İnternetin kesilmez." },
                                leading = { RoundIcon(Icons.Signal, highlight = offlineOn) },
                                trailing = { if (OfflineLink.isActive) TextAction("Kes") { OfflineLink.disconnect(ctx) } },
                                onClick = { if (!OfflineLink.isActive) offlinePerm.launch(arrayOf(offlinePermission())) },
                            )
                        }
                        Divider()
                        ListRow(
                            title = "Uygulaması olmayan biriyle paylaş",
                            subtitle = "QR kodu okutur, tarayıcıdan indirir. iPhone'da da olur.",
                            leading = { RoundIcon(Icons.Globe) },
                            trailing = { Icon(Icons.Chevron, null, tint = Ha.slate, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                if (Hub.selected.isEmpty()) toast(ctx, "Önce paylaşacağın dosyaları seç")
                                else {
                                    ShareServer.start(ctx, Hub.selected.toList())
                                    onShare()
                                }
                            },
                        )
                    }
                    if (peers.isNotEmpty()) {
                        Row(Modifier.padding(top = 4.dp)) { TextAction("Listede yok mu? IP adresiyle ekle") { showIp = true } }
                    }
                }
            }

            if (transfers.isNotEmpty()) {
                item {
                    Column {
                        SectionTitle("Aktarımlar") {
                            if (transfers.any { it.finished }) TextAction("Bitenleri kaldır") { Hub.clearFinished() }
                        }
                        Card {
                            if (tick < 0) Text("")
                            transfers.forEachIndexed { i, t ->
                                if (i > 0) Divider()
                                TransferRow(t, tick)
                            }
                        }
                    }
                }
            }
        }

        // Çoklu gönderim: sekme çubuğunun üstünde yüzen cam kapsül
        AnimatedVisibility(
            sel.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp),
            enter = scaleIn(initialScale = 0.85f) + fadeIn(),
            exit = scaleOut(targetScale = 0.85f) + fadeOut(),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton("${sel.size} cihaza gönder", icon = Icons.Mark, tint = Ha.lake.copy(alpha = 0.85f), enabled = hasContent) {
                    send(peers.filter { it.id in sel })
                }
                GlassButton("Vazgeç") { sel.clear() }
            }
        }
    }

    if (showIp) {
        TextDialog(
            "IP adresiyle ekle", "Bilgisayardaki HızlıAktar penceresinin üstünde IP adresi yazar.",
            "", "Ekle", placeholder = "192.168.1.20", onDismiss = { showIp = false },
        ) { ip ->
            showIp = false
            thread(isDaemon = true) {
                val p = Hub.discovery.probe(ip)
                act.runOnUiThread { toast(ctx, if (p != null) "${p.name} eklendi" else "$ip adresinde HızlıAktar bulunamadı") }
            }
        }
    }
    if (showText) {
        TextDialog(
            "Yazı veya link", "Link gönderirsen karşı tarafta tarayıcıda açılır, yazı gönderirsen panoya kopyalanır.",
            pendingText ?: "", "Ekle", placeholder = "https://…", multiline = true, offerPaste = true,
            onDismiss = { showText = false },
        ) { v ->
            Hub.pendingText.value = v
            showText = false
        }
    }
}

@Composable
fun RoundIcon(icon: ImageVector, highlight: Boolean = false, size: Dp = 48.dp) {
    Box(
        Modifier.size(size).background(if (highlight) Ha.lake else Ha.lakeSoft, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = if (highlight) Ha.onLake else Ha.lake, modifier = Modifier.size(size * 0.46f)) }
}

@Composable
fun PickTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .height(112.dp)
            .liquidClick(CardShape, onClick = onClick)
            .background(Ha.surface)
            .border(1.dp, Ha.edge, CardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        RoundIcon(icon, size = 40.dp)
        Text(label, style = Type.bodyStrong.copy(fontSize = 14.sp, lineHeight = 18.sp), color = Ha.ink, maxLines = 2)
    }
}

@Composable
fun Thumb(item: SendItem, onRemove: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, item.uri) {
        value = withContext(Dispatchers.IO) {
            try {
                ctx.contentResolver.loadThumbnail(item.uri, android.util.Size(220, 220), null).asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
    }
    Box(Modifier.size(width = 80.dp, height = 82.dp)) {
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .size(74.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Ha.lakeSoft),
            contentAlignment = Alignment.Center,
        ) {
            val b = bmp
            if (b != null) {
                Image(b, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(6.dp)) {
                    Icon(iconFor(item.name), null, tint = Ha.lake, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(item.name, style = Type.caption.copy(fontSize = 10.sp, lineHeight = 12.sp), color = Ha.slate, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(24.dp)
                .liquidClick(CircleShape, onClick = onRemove)
                .background(Ha.ink),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Close, "Çıkar", tint = Ha.bg, modifier = Modifier.size(12.dp)) }
    }
}

@Composable
fun TransferRow(t: Transfer, @Suppress("UNUSED_PARAMETER") tick: Int = 0) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundIcon(if (t.incoming) Icons.ArrowDown else Icons.ArrowUp, size = 40.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            val what = if (t.count == 0) (if (isUrl(t.text ?: "")) "link" else "yazı") else ""
            Text(
                when {
                    t.incoming && t.count == 0 -> "${t.peerName} bir $what gönderdi"
                    t.incoming -> "${t.peerName} gönderiyor"
                    t.count == 0 -> "${t.peerName} cihazına $what"
                    else -> "${t.peerName} cihazına"
                },
                style = Type.bodyStrong, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when {
                !t.finished -> {
                    if (t.count > 0) {
                        Spacer(Modifier.height(8.dp))
                        Progress(t.fraction)
                        Spacer(Modifier.height(6.dp))
                    }
                    Text(
                        t.status ?: "%${(t.fraction * 100).toInt()}, ${fmtSize(t.doneBytes)} / ${fmtSize(t.total)}, ${fmtSpeed(t.speed())}",
                        style = Type.caption, color = Ha.slate,
                    )
                }
                t.success && t.count == 0 -> Text(
                    if (t.incoming) "Panoya kopyalandı" else "Gönderildi", style = Type.caption, color = Ha.moss,
                )
                t.success -> Text(
                    "${t.count} dosya, ${fmtSize(t.total)}, ortalama ${fmtSpeed(t.speed())}",
                    style = Type.caption, color = Ha.moss,
                )
                else -> Text(t.error ?: "Bağlantı koptu", style = Type.caption, color = Ha.danger)
            }
        }
        if (!t.finished) TextAction("Durdur", color = Ha.danger) { Hub.cancel(t) }
    }
}

// ───────────────────────── Geçmiş ─────────────────────────

private fun dayLabel(time: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = time }
    val now = Calendar.getInstance()
    fun same(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    if (same(c, now)) return "Bugün"
    now.add(Calendar.DAY_OF_YEAR, -1)
    if (same(c, now)) return "Dün"
    return SimpleDateFormat("d MMMM yyyy", Locale("tr")).format(Date(time))
}

private fun clock(time: Long): String = SimpleDateFormat("HH:mm", Locale("tr")).format(Date(time))

@Composable
fun HistoryScreen(onResend: () -> Unit) {
    val ctx = LocalContext.current
    val list by HistoryStore.entries.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    val groups = list.groupBy { dayLabel(it.time) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = screenPadding(),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            ScreenTitle("Geçmiş") {
                if (list.isNotEmpty()) TextAction("Temizle", color = Ha.danger) { HistoryStore.clear() }
            }
        }
        if (list.isEmpty()) {
            item {
                Card {
                    Column(Modifier.padding(18.dp)) {
                        Text("Henüz bir şey yok", style = Type.bodyStrong, color = Ha.ink)
                        Spacer(Modifier.height(4.dp))
                        Text("Gönderdiğin ve aldığın dosyalar burada listelenir.", style = Type.caption, color = Ha.slate)
                    }
                }
            }
        }
        groups.forEach { (label, entries) ->
            item(key = label) {
                Column {
                    SectionTitle(label)
                    Card {
                        entries.forEachIndexed { i, e ->
                            if (i > 0) Divider()
                            HistoryRow(e, open == e.id, onToggle = { open = if (open == e.id) null else e.id }) {
                                val ok = e.files.filter { HistoryStore.readable(ctx, it) }
                                if (ok.isEmpty()) {
                                    toast(ctx, "Bu dosyalara artık erişilemiyor")
                                } else {
                                    Hub.selected.clear()
                                    ok.forEach { f -> f.uri?.let { u -> Hub.selected.add(SendItem(Uri.parse(u), f.name, f.size)) } }
                                    toast(ctx, if (ok.size < e.files.size) "${ok.size} dosya hazır, kalanlara erişilemiyor" else "Dosyalar hazır, cihaz seç")
                                    onResend()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HistoryRow(e: HistoryEntry, open: Boolean, onToggle: () -> Unit, onResend: () -> Unit) {
    val ctx = LocalContext.current
    val rot by animateFloatAsState(if (open) 90f else 0f, label = "rot")
    val first = e.files.firstOrNull()?.name ?: ""
    val more = if (e.files.size > 1) " ve ${e.files.size - 1} dosya daha" else ""
    ListRow(
        title = if (e.incoming) "${e.peer} gönderdi" else "${e.peer} cihazına gönderdin",
        subtitle = "$first$more\n${clock(e.time)}, ${fmtSize(e.total)}" + if (!e.success) ", tamamlanmadı" else "",
        leading = { RoundIcon(if (e.incoming) Icons.ArrowDown else Icons.ArrowUp, size = 40.dp) },
        trailing = { Icon(Icons.Chevron, null, tint = Ha.slate, modifier = Modifier.size(18.dp).rotate(rot)) },
        onClick = onToggle,
    )
    AnimatedVisibility(open) {
        Column(Modifier.padding(start = 70.dp, end = 16.dp, bottom = 14.dp)) {
            e.files.forEach { f ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .liquidClick(RoundedCornerShape(10.dp), enabled = e.incoming && f.uri != null) { openFile(ctx, f) }
                        .padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(iconFor(f.name), null, tint = Ha.slate, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(f.name, style = Type.caption, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(fmtSize(f.size), style = Type.caption, color = Ha.slate)
                }
            }
            if (!e.incoming) {
                Spacer(Modifier.height(8.dp))
                QuietButton("Yeniden gönder", icon = Icons.Mark, onClick = onResend)
            }
        }
    }
}

private fun openFile(ctx: android.content.Context, f: HistoryFile) {
    val u = f.uri ?: return
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.name.substringAfterLast('.', "").lowercase()) ?: "*/*"
    try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(u), mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (e: ActivityNotFoundException) {
        toast(ctx, "Bu dosyayı açacak uygulama yok")
    } catch (e: Exception) {
        toast(ctx, "Dosya açılamadı, silinmiş olabilir")
    }
}

// ───────────────────────── Ayarlar ─────────────────────────

@Composable
fun SettingsScreen() {
    val ctx = LocalContext.current
    val visible by Hub.visible.collectAsState()
    val offlineState by OfflineLink.state.collectAsState()
    var always by remember { mutableStateOf(Prefs.alwaysVisible) }
    var paired by remember { mutableStateOf(Prefs.pairedPc) }
    var name by remember { mutableStateOf(Prefs.deviceName) }
    var showName by remember { mutableStateOf(false) }
    var trusted by remember { mutableStateOf(Prefs.trustedDevices()) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tick++
            if (tick % 3 == 0) trusted = Prefs.trustedDevices()
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val txt = r.contents ?: return@rememberLauncherForActivityResult
        val pc = PairedPc.fromQr(txt)
        if (pc == null) toast(ctx, "Bu bir HızlıAktar QR kodu değil")
        else {
            Prefs.pairedPc = pc
            Prefs.trust(pc.id, pc.name)
            thread(isDaemon = true) { pc.ips.any { Hub.discovery.probe(it, 1500)?.id == pc.id } }
            paired = pc
            trusted = Prefs.trustedDevices()
            toast(ctx, "${pc.name} ile eşleştin")
        }
    }
    val offlinePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        paired?.let { OfflineLink.connect(ctx, it) }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = screenPadding(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item { ScreenTitle("Ayarlar") }

        item {
            Column {
                SectionTitle("Görünürlük")
                Card {
                    if (tick < 0) Text("")
                    ListRow(
                        title = "Arka planda da görünür ol",
                        subtitle = when {
                            always -> "Hep açık. Pil biraz daha fazla harcanır."
                            visible -> "${Hub.visibleMinutesLeft()} dakika daha açık, sonra kendiliğinden kapanır."
                            else -> "Kapalı. Uygulama açıkken yine herkes seni görür."
                        },
                        trailing = {
                            Toggle(visible) { on ->
                                if (on) Hub.setVisibleFor(10) else {
                                    Hub.turnOffVisibility()
                                    always = false
                                }
                            }
                        },
                    )
                    Divider()
                    ListRow(
                        title = "10 dakika sonra kapanmasın",
                        subtitle = "Uygulama kapalıyken de hep dosya alabilirsin.",
                        trailing = { Toggle(always) { always = it; Hub.setAlwaysVisible(it) } },
                    )
                    if (Build.VERSION.SDK_INT >= 33) {
                        Divider()
                        ListRow(
                            title = "Hızlı ayarlara kutucuk ekle",
                            subtitle = "Ekranın üstünden aşağı çekip tek dokunuşla görünür olursun.",
                            leading = { RoundIcon(Icons.Mark, size = 40.dp) },
                            onClick = {
                                try {
                                    val sbm = ctx.getSystemService(StatusBarManager::class.java)
                                    sbm.requestAddTileService(
                                        ComponentName(ctx, HizliTile::class.java),
                                        "HızlıAktar",
                                        android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_tile),
                                        ctx.mainExecutor,
                                    ) { }
                                } catch (e: Exception) {
                                    toast(ctx, "Hızlı ayarları düzenleyip HızlıAktar'ı elle ekleyebilirsin")
                                }
                            },
                        )
                    }
                }
            }
        }

        item {
            Column {
                SectionTitle("Bu cihaz")
                Card {
                    ListRow(
                        title = name,
                        subtitle = "Diğer cihazlarda bu adla görünürsün",
                        trailing = { TextAction("Değiştir") { showName = true } },
                    )
                    Divider()
                    ListRow(
                        title = "Gelen dosyalar",
                        subtitle = "İndirilenler klasöründe, HizliAktar içinde. Klasörler yapısıyla gelir.",
                        trailing = { Icon(Icons.Chevron, null, tint = Ha.slate, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            try {
                                ctx.startActivity(Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Exception) {
                            }
                        },
                    )
                }
            }
        }

        item {
            Column {
                SectionTitle("İnternetsiz bağlantı")
                Card {
                    val pc = paired
                    if (pc == null) {
                        ListRow(
                            title = "Bilgisayarla eşleş",
                            subtitle = "PC'de \"Telefonu eşleştir\" deyip çıkan QR kodu okut. Bir kere yeterli.",
                            leading = { RoundIcon(Icons.Qr, size = 40.dp) },
                            onClick = {
                                scanner.launch(
                                    ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        .setPrompt("Bilgisayar ekranındaki QR kodu okut")
                                        .setBeepEnabled(false).setOrientationLocked(false)
                                )
                            },
                        )
                    } else {
                        ListRow(
                            title = pc.name,
                            subtitle = offlineState.ifEmpty { "Aynı Wi-Fi'da değilken doğrudan bağlanırsın, internetin kesilmez." },
                            leading = { Avatar(pc.name, "windows", false, size = 40.dp) },
                            trailing = {
                                if (OfflineLink.isActive) TextAction("Kes") { OfflineLink.disconnect(ctx) }
                                else TextAction("Bağlan") { offlinePerm.launch(arrayOf(offlinePermission())) }
                            },
                        )
                        Divider()
                        ListRow(
                            title = "Eşleşmeyi kaldır",
                            onClick = {
                                OfflineLink.disconnect(ctx)
                                Prefs.pairedPc = null
                                paired = null
                            },
                        )
                    }
                }
            }
        }

        item {
            Column {
                SectionTitle("Cihazlarım")
                Card {
                    Text(
                        "Bu cihazlarla aktarım şifreli ve doğrulanmış gider, gelen dosyalar sormadan alınır.",
                        style = Type.caption, color = Ha.slate,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
                    )
                    if (trusted.isEmpty()) {
                        Text(
                            "Henüz yok. Gelen bir isteği kabul ederken \"Bu cihazdan hep kabul et\"i açarsan buraya eklenir.",
                            style = Type.caption, color = Ha.slate,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 6.dp),
                        )
                    }
                    trusted.forEachIndexed { i, (id, n) ->
                        if (i > 0) Divider()
                        ListRow(
                            title = n,
                            leading = { Avatar(n, "?", false, size = 40.dp) },
                            trailing = {
                                TextAction("Kaldır", color = Ha.danger) {
                                    Prefs.untrust(id)
                                    trusted = Prefs.trustedDevices()
                                }
                            },
                        )
                    }
                }
            }
        }

        item {
            Text("HızlıAktar ${versionName(ctx)}", style = Type.caption, color = Ha.slate, modifier = Modifier.padding(start = 4.dp))
        }
    }

    if (showName) {
        TextDialog("Cihaz adı", "Diğer cihazlarda bu adla görünürsün.", name, "Kaydet", onDismiss = { showName = false }) { v ->
            Prefs.deviceName = v
            name = Prefs.deviceName
            showName = false
        }
    }
}

private fun versionName(ctx: android.content.Context): String = try {
    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
} catch (e: Exception) {
    ""
}

// ───────────────────────── QR ile paylaşım ─────────────────────────

@Composable
fun QrImage(text: String, size: Dp) {
    val bmp = remember(text) {
        try {
            BarcodeEncoder().encodeBitmap(text, BarcodeFormat.QR_CODE, 640, 640).asImageBitmap()
        } catch (e: Exception) {
            null
        }
    }
    Box(
        Modifier.size(size).clip(RoundedCornerShape(22.dp)).background(Color.White).padding(14.dp),
        contentAlignment = Alignment.Center,
    ) { bmp?.let { Image(it, "QR kod", modifier = Modifier.fillMaxSize()) } }
}

@Composable
fun ShareScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st by ShareServer.state.collectAsState()
    val hsPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ShareServer.startHotspot(ctx)
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = screenPadding(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.Back, "Geri", onClick = onBack)
                Spacer(Modifier.width(14.dp))
                Text("QR ile paylaş", style = Type.heading, color = Ha.ink)
            }
        }
        item {
            Text(
                "Karşındaki kişi telefonunun kamerasıyla okutsun, dosyalar tarayıcıda açılır. Bir şey kurması gerekmez, iPhone'da da çalışır.",
                style = Type.body, color = Ha.slate,
            )
        }
        val s = st
        val hs = s?.hotspot
        if (hs != null) {
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("1. Önce bu kodla telefonumun ağına bağlansın", style = Type.bodyStrong, color = Ha.ink, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(14.dp))
                        QrImage(hs.wifiQr(), 220.dp)
                        Spacer(Modifier.height(10.dp))
                        Text("Ağ: ${hs.ssid}\nŞifre: ${hs.pass}", style = Type.caption, color = Ha.slate, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        item {
            Card {
                Column(Modifier.fillMaxWidth().padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (hs != null) {
                        Text("2. Sonra bu kodu okutsun", style = Type.bodyStrong, color = Ha.ink, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(14.dp))
                    }
                    val url = s?.url
                    if (s != null && url != null) {
                        QrImage(url, if (hs != null) 220.dp else 260.dp)
                        Spacer(Modifier.height(12.dp))
                        Text(url, style = Type.caption, color = Ha.slate)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (s.downloads == 0) "Henüz kimse indirmedi" else "${s.downloads} kez indirildi",
                            style = Type.bodyStrong, color = if (s.downloads > 0) Ha.moss else Ha.slate,
                        )
                        val err = s.error
                        if (err != null) {
                            Spacer(Modifier.height(8.dp))
                            Text(err, style = Type.caption, color = Ha.danger, modifier = Modifier.fillMaxWidth())
                        }
                    } else {
                        Text(s?.error ?: "Hazırlanıyor…", style = Type.body, color = Ha.slate, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (hs == null) {
            item {
                Card {
                    ListRow(
                        title = "Aynı Wi-Fi'da değil misiniz?",
                        subtitle = "Telefonun geçici bir ağ açsın, internet gerekmez. Bu sırada senin Wi-Fi'ın kısa süre kopabilir.",
                        leading = { RoundIcon(Icons.Signal, size = 40.dp) },
                        onClick = { hsPerm.launch(arrayOf(offlinePermission())) },
                    )
                }
            }
        }
        item { GlassButton("Paylaşımı bitir", Modifier.fillMaxWidth(), tint = Ha.lake.copy(alpha = 0.85f), onClick = onBack) }
    }
}

// ───────────────────────── Diyaloglar ─────────────────────────

/** Cam pencere: Android 12+ arkasını bulanıklaştırır, eski sürümlerde koyulaştırır. */
@Composable
fun Sheet(onDismiss: () -> Unit, dismissable: Boolean = true, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = { if (dismissable) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable),
    ) {
        val view = LocalView.current
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= 31) {
                (view.parent as? DialogWindowProvider)?.window?.let { w ->
                    w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                    w.attributes = w.attributes.apply { blurBehindRadius = 48 }
                    w.setDimAmount(0.18f)
                }
            }
        }
        val shape = RoundedCornerShape(30.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .glassSurface(shape, tint = Ha.surfaceHi.copy(alpha = if (canBlur) 0.55f else 0.4f), elevation = 30.dp)
                .padding(22.dp),
        ) { content() }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, placeholder: String = "", multiline: Boolean = false) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = !multiline,
        maxLines = if (multiline) 6 else 1,
        textStyle = Type.body.copy(color = Ha.ink),
        cursorBrush = SolidColor(Ha.lake),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (multiline) 96.dp else 0.dp)
                    .background(Ha.bg.copy(alpha = 0.7f), ControlShape)
                    .border(1.dp, Ha.edge, ControlShape)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (value.isEmpty()) Text(placeholder, style = Type.body, color = Ha.slate)
                inner()
            }
        },
    )
}

@Composable
fun TextDialog(
    title: String,
    sub: String,
    initial: String,
    action: String,
    placeholder: String = "",
    multiline: Boolean = false,
    offerPaste: Boolean = false,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    val ctx = LocalContext.current
    var v by remember { mutableStateOf(initial) }
    Sheet(onDismiss) {
        Text(title, style = Type.heading, color = Ha.ink)
        Spacer(Modifier.height(4.dp))
        Text(sub, style = Type.caption, color = Ha.slate)
        Spacer(Modifier.height(16.dp))
        Field(v, { v = it }, placeholder, multiline)
        if (offerPaste) {
            Row(Modifier.padding(top = 6.dp)) {
                TextAction("Panodan yapıştır") {
                    try {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        val t = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                        if (!t.isNullOrBlank()) v = t.trim() else toast(ctx, "Panoda yazı yok")
                    } catch (_: Exception) {
                        toast(ctx, "Panoya erişilemedi")
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Vazgeç", Modifier.weight(1f), onClick = onDismiss)
            PrimaryButton(action, Modifier.weight(1f), enabled = v.isNotBlank()) { onDone(v.trim()) }
        }
    }
}

@Composable
fun OfferDialog(o: IncomingOffer) {
    var always by remember(o) { mutableStateOf(false) }
    val textOnly = o.files.isEmpty()
    Sheet(onDismiss = {}, dismissable = false) {
        RoundIcon(if (textOnly) Icons.Text else Icons.ArrowDown, size = 44.dp)
        Spacer(Modifier.height(14.dp))
        Text(
            if (textOnly) "${o.senderName} sana ${if (isUrl(o.text ?: "")) "bir link" else "bir yazı"} göndermek istiyor"
            else "${o.senderName} sana dosya göndermek istiyor",
            style = Type.heading, color = Ha.ink,
        )
        Spacer(Modifier.height(4.dp))
        if (!textOnly) Text("${o.files.size} dosya, ${fmtSize(o.total)}", style = Type.caption, color = Ha.slate)
        Spacer(Modifier.height(12.dp))
        o.text?.let {
            Text(it, style = Type.body, color = Ha.ink, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(8.dp))
        }
        o.files.take(5).forEach {
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(it.first), null, tint = Ha.slate, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(it.first, style = Type.caption, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (o.files.size > 5) Text("ve ${o.files.size - 5} dosya daha", style = Type.caption, color = Ha.slate)
        o.code?.let {
            Spacer(Modifier.height(10.dp))
            Text(
                "Doğrulama kodu $it. Gönderenin ekranında da aynısı yazıyorsa güvenli.",
                style = Type.caption, color = Ha.slate,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Bu cihazdan hep kabul et", style = Type.body, color = Ha.ink, modifier = Modifier.weight(1f))
            Toggle(always) { always = it }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Reddet", Modifier.weight(1f)) { Hub.decide(o, false, false) }
            PrimaryButton("Kabul et", Modifier.weight(1f)) { Hub.decide(o, true, always) }
        }
    }
}
