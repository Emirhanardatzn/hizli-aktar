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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Hub.init(applicationContext)
        handleIntent(intent)
        setContent {
            val dark = isSystemInDarkTheme()
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { MainScreen(this) }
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

private val Green = Color(0xFF2E7D32)

@Composable
fun MainScreen(act: MainActivity) {
    val ctx = LocalContext.current
    val peersMap by Hub.discovery.peers.collectAsState()
    val transfers by Hub.transfers.collectAsState()
    val offer by Hub.pendingOffer.collectAsState()
    val offlineState by OfflineLink.state.collectAsState()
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

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        act.addUris(uris)
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        act.addUris(uris)
    }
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

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Başlık
        item {
            Column {
                Text("HızlıAktar", fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Bu cihaz: $myName  ✎",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.clickable { showName = true },
                )
                Text(
                    "Gelen dosyalar: İndirilenler › HizliAktar",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Gönderilecekler
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    val total = Hub.selected.sumOf { it.size }
                    Text(
                        if (Hub.selected.isEmpty()) "1) Ne göndereceksin?"
                        else "1) Gönderilecekler: ${Hub.selected.size} dosya · ${fmtSize(total)}",
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }) { Text("🖼️ Foto / Video") }
                        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }) { Text("📁 Dosya") }
                    }
                    if (Hub.selected.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Hub.selected.toList().forEach { item ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    item.name,
                                    Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(fmtSize(item.size), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { Hub.selected.remove(item) }) { Text("✕") }
                            }
                        }
                        TextButton(onClick = { Hub.selected.clear() }) { Text("Hepsini temizle") }
                    }
                }
            }
        }

        // Yakındaki cihazlar
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("2) Göndermek için cihaza dokun", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    if (peers.isEmpty()) {
                        Text(
                            "Aranıyor… PC'de HızlıAktar açık olmalı ve aynı Wi-Fi'da (ya da internetsiz modda) olmalısınız.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    peers.forEach { p ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (Hub.selected.isEmpty()) {
                                        toast("Önce gönderilecek dosyaları seç")
                                    } else {
                                        Hub.sendTo(p, Hub.selected.toList())
                                        Hub.selected.clear()
                                        toast("Gönderiliyor → ${p.name}")
                                    }
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (p.os == "windows") "💻" else "📱", fontSize = 26.sp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.Medium)
                                Text(p.ip, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Gönder ›", color = MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider()
                    }
                    TextButton(onClick = { showIp = true }) { Text("Bulamadın mı? IP ile ekle") }
                }
            }
        }

        // İnternetsiz bağlantı
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("📡 İnternetsiz bağlantı", fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    val pc = paired
                    if (pc == null) {
                        Text(
                            "Wi-Fi/internet yokken de gönderebilmek için PC'yle bir kere eşleş. PC'de \"Telefonu eşleştir\" deyip çıkan QR kodu okut.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            scanner.launch(
                                ScanOptions()
                                    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    .setPrompt("PC ekranındaki QR kodu okut")
                                    .setBeepEnabled(false)
                                    .setOrientationLocked(false)
                            )
                        }) { Text("PC ile eşleştir (QR okut)") }
                    } else {
                        Text("Eşli PC: ${pc.name}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "PC'de durum \"Açık ✓\" yazarken buraya bas. Olmazsa telefonun Wi-Fi ayarlarından PC ekranında yazan ağa (şifresiyle) elle bağlan, uygulama yine çalışır.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (offlineState.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Text(offlineState, color = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!OfflineLink.isActive) {
                                Button(onClick = {
                                    val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
                                    else Manifest.permission.ACCESS_FINE_LOCATION
                                    offlinePerm.launch(arrayOf(perm))
                                }) { Text("İnternetsiz bağlan") }
                            } else {
                                OutlinedButton(onClick = { OfflineLink.disconnect(ctx) }) { Text("Bağlantıyı kes") }
                            }
                            TextButton(onClick = {
                                OfflineLink.disconnect(ctx)
                                Prefs.pairedPc = null
                                paired = null
                            }) { Text("Eşleşmeyi sil") }
                        }
                    }
                }
            }
        }

        // Aktarımlar
        if (transfers.isNotEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Aktarımlar", fontWeight = FontWeight.SemiBold)
                        if (tick < 0) Text("") // her 0.4 sn'de ilerlemeyi yeniler
                        transfers.forEach { t -> TransferRow(t) }
                        if (transfers.any { it.finished }) {
                            TextButton(onClick = { Hub.clearFinished() }) { Text("Bitenleri temizle") }
                        }
                    }
                }
            }
        }
    }

    offer?.let { OfferDialog(it) }

    if (showIp) {
        var ip by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showIp = false },
            title = { Text("IP ile cihaz ekle") },
            text = {
                Column {
                    Text("PC uygulamasının üstünde yazan IP adresini gir.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = ip, onValueChange = { ip = it }, singleLine = true, placeholder = { Text("192.168.1.20") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    val target = ip.trim()
                    showIp = false
                    thread(isDaemon = true) {
                        val p = Hub.discovery.probe(target)
                        act.runOnUiThread { toast(if (p != null) "Eklendi: ${p.name}" else "Bulunamadı: $target") }
                    }
                }) { Text("Ekle") }
            },
            dismissButton = { TextButton(onClick = { showIp = false }) { Text("Vazgeç") } },
        )
    }

    if (showName) {
        var n by remember { mutableStateOf(myName) }
        AlertDialog(
            onDismissRequest = { showName = false },
            title = { Text("Cihaz adı") },
            text = { OutlinedTextField(value = n, onValueChange = { n = it }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    Prefs.deviceName = n
                    myName = Prefs.deviceName
                    showName = false
                }) { Text("Kaydet") }
            },
            dismissButton = { TextButton(onClick = { showName = false }) { Text("Vazgeç") } },
        )
    }
}

@Composable
fun TransferRow(t: Transfer) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(
            "${if (t.incoming) "↓ Gelen" else "↑ Giden"} · ${t.peerName}",
            fontWeight = FontWeight.Medium,
        )
        when {
            !t.finished -> {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { t.fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(2.dp))
                Text(
                    t.status ?: "${fmtSize(t.doneBytes)} / ${fmtSize(t.total)} · ${fmtSpeed(t.speed())} · ${t.filesDone}/${t.count} dosya",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            t.success -> Text(
                "✓ Tamamlandı · ${t.count} dosya · ${fmtSize(t.total)} · ort. ${fmtSpeed(t.speed())}",
                color = Green,
                style = MaterialTheme.typography.bodySmall,
            )
            else -> Text(
                "✗ ${t.error ?: "Hata"}",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun OfferDialog(o: IncomingOffer) {
    var always by remember(o) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { },
        title = { Text("${o.senderName} dosya göndermek istiyor") },
        text = {
            Column {
                Text("${o.files.size} dosya · ${fmtSize(o.total)}")
                Spacer(Modifier.height(6.dp))
                o.files.take(5).forEach {
                    Text("• ${it.first}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                if (o.files.size > 5) Text("… ve ${o.files.size - 5} dosya daha", style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = always, onCheckedChange = { always = it })
                    Text("Bu cihazdan hep otomatik kabul et", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { Button(onClick = { Hub.decide(o, true, always) }) { Text("Kabul et") } },
        dismissButton = { TextButton(onClick = { Hub.decide(o, false, false) }) { Text("Reddet") } },
    )
}
