package com.emirhan.hizliaktar

import android.Manifest
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

enum class Screen { Home, History, Settings, Share }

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
    }

    override fun onStop() {
        super.onStop()
        Hub.onUiStop()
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
            val items = uris.mapNotNull { u ->
                // Geçmişten "yeniden gönder" diyebilmek için okuma iznini kalıcı yapmayı dene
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

@Composable
fun App(act: MainActivity) {
    var screen by remember { mutableStateOf(Screen.Home) }
    val offer by Hub.pendingOffer.collectAsState()
    val back: () -> Unit = {
        if (screen == Screen.Share) ShareServer.stop()
        screen = Screen.Home
    }
    BackHandler(enabled = screen != Screen.Home) { back() }

    Box(Modifier.fillMaxSize().background(Ha.bg)) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
            label = "screen",
        ) { s ->
            when (s) {
                Screen.Home -> HomeScreen(act) { screen = it }
                Screen.History -> HistoryScreen(onBack = back, onResend = { screen = Screen.Home })
                Screen.Settings -> SettingsScreen(onBack = back)
                Screen.Share -> ShareScreen(onBack = back)
            }
        }
    }
    offer?.let { OfferDialog(it) }
}

fun toast(ctx: android.content.Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

private fun offlinePermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

@Composable
fun TopBar(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(Icons.Back, "Geri", onBack)
        Spacer(Modifier.width(14.dp))
        Text(title, style = Type.heading, color = Ha.ink, modifier = Modifier.weight(1f))
        trailing()
    }
}

// ───────────────────────── Ana ekran ─────────────────────────

@Composable
fun HomeScreen(act: MainActivity, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val peersMap by Hub.discovery.peers.collectAsState()
    val transfers by Hub.transfers.collectAsState()
    val offlineState by OfflineLink.state.collectAsState()
    val offlineOn by OfflineLink.connected.collectAsState()
    val sel = remember { mutableStateListOf<String>() }
    var tick by remember { mutableIntStateOf(0) }
    var showIp by remember { mutableStateOf(false) }
    val paired = remember { Prefs.pairedPc }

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
    val offlinePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        paired?.let { OfflineLink.connect(ctx, it) }
    }

    val peers = peersMap.values.sortedBy { it.name.lowercase() }
    val hasFiles = Hub.selected.isNotEmpty()

    fun send(list: List<Peer>) {
        if (!hasFiles) {
            toast(ctx, "Önce ne göndereceğini seç")
            return
        }
        Hub.sendTo(list, Hub.selected.toList())
        Hub.selected.clear()
        sel.clear()
        toast(ctx, if (list.size == 1) "${list[0].name} cihazına gönderiliyor" else "${list.size} cihaza gönderiliyor")
    }

    fun toggle(id: String) {
        if (id in sel) sel.remove(id) else sel.add(id)
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().safeDrawingPadding(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = if (sel.isNotEmpty()) 120.dp else 36.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            // Başlık
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(44.dp).background(Ha.lake, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Mark, null, tint = Ha.onLake, modifier = Modifier.size(24.dp)) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("HızlıAktar", style = Type.title.copy(fontSize = 26.sp, lineHeight = 30.sp), color = Ha.ink)
                        Text("${Prefs.deviceName} olarak görünüyorsun", style = Type.caption, color = Ha.slate, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconAction(Icons.History, "Geçmiş") { go(Screen.History) }
                    Spacer(Modifier.width(8.dp))
                    IconAction(Icons.Sliders, "Ayarlar") { go(Screen.Settings) }
                }
            }

            // Ne göndereceksin?
            item {
                Column {
                    SectionTitle("Ne göndereceksin?")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PickTile(Icons.Image, "Fotoğraf ve video", Modifier.weight(1f)) {
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }
                        PickTile(Icons.Folder, "Dosya", Modifier.weight(1f)) { filePicker.launch(arrayOf("*/*")) }
                    }
                    AnimatedVisibility(hasFiles) {
                        Card(Modifier.padding(top = 12.dp)) {
                            LazyRow(
                                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(Hub.selected.toList(), key = { it.uri.toString() }) { item ->
                                    Thumb(item) { Hub.selected.remove(item) }
                                }
                            }
                            Row(Modifier.padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${Hub.selected.size} dosya, ${fmtSize(Hub.selected.sumOf { it.size })}",
                                    style = Type.caption, color = Ha.slate, modifier = Modifier.weight(1f),
                                )
                                TextAction("Temizle") { Hub.selected.clear() }
                            }
                        }
                    }
                }
            }

            // Yakındakiler
            item {
                Column {
                    SectionTitle("Yakındakiler") {
                        if (peers.size > 1) Text("Birden fazla seçmek için basılı tut", style = Type.caption, color = Ha.slate)
                    }
                    Card {
                        if (peers.isEmpty()) {
                            Column(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 6.dp)) {
                                Text("Yakında kimse görünmüyor", style = Type.bodyStrong, color = Ha.ink)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Diğer cihazda HızlıAktar'ı aç. Aynı Wi-Fi'da ya da internetsiz bağlantıda olmanız gerekiyor.",
                                    style = Type.caption, color = Ha.slate,
                                )
                            }
                            Row(Modifier.padding(start = 8.dp, bottom = 8.dp)) { TextAction("IP adresiyle ekle") { showIp = true } }
                        }
                        peers.forEachIndexed { i, p ->
                            if (i > 0) Divider()
                            val selected = p.id in sel
                            ListRow(
                                title = p.name,
                                subtitle = (if (p.os == "windows") "Windows bilgisayar" else "Android telefon") +
                                    if (Prefs.isTrusted(p.id)) ", cihazın" else "",
                                leading = { Avatar(p.name, p.os, selected) },
                                trailing = {
                                    if (sel.isEmpty() && hasFiles) Text("Gönder", style = Type.button.copy(fontSize = 14.sp), color = Ha.lake)
                                },
                                onLongClick = { toggle(p.id) },
                                onClick = { if (sel.isNotEmpty()) toggle(p.id) else send(listOf(p)) },
                            )
                        }
                        if (paired != null && peers.none { it.id == paired.id }) {
                            Divider()
                            ListRow(
                                title = "${paired.name} ile doğrudan bağlan",
                                subtitle = offlineState.ifEmpty { "Aynı Wi-Fi'da değilseniz. İnternetin kesilmez." },
                                leading = { RoundIcon(Icons.Signal, highlight = offlineOn) },
                                trailing = {
                                    if (OfflineLink.isActive) TextAction("Kes") { OfflineLink.disconnect(ctx) }
                                },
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
                                if (!hasFiles) toast(ctx, "Önce ne paylaşacağını seç")
                                else {
                                    ShareServer.start(ctx, Hub.selected.toList())
                                    go(Screen.Share)
                                }
                            },
                        )
                    }
                    if (peers.isNotEmpty()) {
                        Row(Modifier.padding(top = 4.dp)) { TextAction("Listede yok mu? IP adresiyle ekle") { showIp = true } }
                    }
                }
            }

            // Aktarımlar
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
                                TransferRow(t)
                            }
                        }
                    }
                }
            }
        }

        // Çoklu gönderim çubuğu
        AnimatedVisibility(
            sel.isNotEmpty(),
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Ha.bg)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PrimaryButton("${sel.size} cihaza gönder", Modifier.weight(1f), icon = Icons.Mark, enabled = hasFiles) {
                    send(peers.filter { it.id in sel })
                }
                QuietButton("Vazgeç") { sel.clear() }
            }
        }
    }

    if (showIp) {
        IpDialog(onDismiss = { showIp = false }) { ip ->
            showIp = false
            thread(isDaemon = true) {
                val p = Hub.discovery.probe(ip)
                act.runOnUiThread { toast(ctx, if (p != null) "${p.name} eklendi" else "$ip adresinde HızlıAktar bulunamadı") }
            }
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
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        RoundIcon(icon, size = 42.dp)
        Text(label, style = Type.bodyStrong, color = Ha.ink)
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
fun TransferRow(t: Transfer) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundIcon(if (t.incoming) Icons.ArrowDown else Icons.ArrowUp, size = 40.dp)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(
                if (t.incoming) "${t.peerName} gönderiyor" else "${t.peerName} cihazına",
                style = Type.bodyStrong, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            when {
                !t.finished -> {
                    Spacer(Modifier.height(8.dp))
                    Progress(t.fraction)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        t.status ?: "%${(t.fraction * 100).toInt()}, ${fmtSize(t.doneBytes)} / ${fmtSize(t.total)}, ${fmtSpeed(t.speed())}",
                        style = Type.caption, color = Ha.slate,
                    )
                }
                t.success -> Text(
                    "${t.count} dosya, ${fmtSize(t.total)}, ortalama ${fmtSpeed(t.speed())}",
                    style = Type.caption, color = Ha.moss,
                )
                else -> Text(t.error ?: "Bağlantı koptu", style = Type.caption, color = Ha.danger)
            }
        }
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
fun HistoryScreen(onBack: () -> Unit, onResend: () -> Unit) {
    val ctx = LocalContext.current
    val list by HistoryStore.entries.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    val groups = list.groupBy { dayLabel(it.time) }

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item {
            TopBar("Geçmiş", onBack) {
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
fun SettingsScreen(onBack: () -> Unit) {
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
        }
    }

    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val txt = r.contents ?: return@rememberLauncherForActivityResult
        val pc = PairedPc.fromQr(txt)
        if (pc == null) toast(ctx, "Bu bir HızlıAktar QR kodu değil")
        else {
            Prefs.pairedPc = pc
            Prefs.trust(pc.id, pc.name)
            paired = pc
            trusted = Prefs.trustedDevices()
            toast(ctx, "${pc.name} ile eşleştin")
        }
    }
    val offlinePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        paired?.let { OfflineLink.connect(ctx, it) }
    }

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item { TopBar("Ayarlar", onBack) }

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
                        subtitle = "İndirilenler klasöründe, HizliAktar içinde",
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
                        "Bu cihazlardan gelen dosyalar sormadan alınır.",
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
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item { TopBar("QR ile paylaş", onBack) }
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
        item { PrimaryButton("Paylaşımı bitir", Modifier.fillMaxWidth(), onClick = onBack) }
    }
}

// ───────────────────────── Diyaloglar ─────────────────────────

@Composable
fun Sheet(onDismiss: () -> Unit, dismissable: Boolean = true, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = { if (dismissable) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable),
    ) {
        val shape = RoundedCornerShape(28.dp)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(Ha.surfaceHi)
                .border(1.dp, Ha.edge, shape)
                .padding(22.dp),
        ) { content() }
    }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, placeholder: String = "") {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = Type.body.copy(color = Ha.ink),
        cursorBrush = SolidColor(Ha.lake),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(Ha.bg, ControlShape)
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
fun TextDialog(title: String, sub: String, initial: String, action: String, placeholder: String = "", onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    Sheet(onDismiss) {
        Text(title, style = Type.heading, color = Ha.ink)
        Spacer(Modifier.height(4.dp))
        Text(sub, style = Type.caption, color = Ha.slate)
        Spacer(Modifier.height(16.dp))
        Field(v, { v = it }, placeholder)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuietButton("Vazgeç", Modifier.weight(1f), onClick = onDismiss)
            PrimaryButton(action, Modifier.weight(1f), enabled = v.isNotBlank()) { onDone(v.trim()) }
        }
    }
}

@Composable
fun IpDialog(onDismiss: () -> Unit, onDone: (String) -> Unit) {
    TextDialog(
        "IP adresiyle ekle",
        "Bilgisayardaki HızlıAktar penceresinin üstünde IP adresi yazar.",
        "", "Ekle", placeholder = "192.168.1.20", onDismiss = onDismiss, onDone = onDone,
    )
}

@Composable
fun OfferDialog(o: IncomingOffer) {
    var always by remember(o) { mutableStateOf(false) }
    Sheet(onDismiss = {}, dismissable = false) {
        RoundIcon(Icons.ArrowDown, size = 44.dp)
        Spacer(Modifier.height(14.dp))
        Text("${o.senderName} sana dosya göndermek istiyor", style = Type.heading, color = Ha.ink)
        Spacer(Modifier.height(4.dp))
        Text("${o.files.size} dosya, ${fmtSize(o.total)}", style = Type.caption, color = Ha.slate)
        Spacer(Modifier.height(14.dp))
        o.files.take(5).forEach {
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(iconFor(it.first), null, tint = Ha.slate, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(it.first, style = Type.caption, color = Ha.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (o.files.size > 5) Text("ve ${o.files.size - 5} dosya daha", style = Type.caption, color = Ha.slate)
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
