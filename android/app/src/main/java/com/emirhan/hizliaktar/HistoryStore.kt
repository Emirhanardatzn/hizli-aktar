package com.emirhan.hizliaktar

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class HistoryFile(val name: String, val size: Long, val uri: String?)

data class HistoryEntry(
    val id: Long,
    val time: Long,
    val incoming: Boolean,
    val peer: String,
    val success: Boolean,
    val files: List<HistoryFile>,
) {
    val total: Long get() = files.sumOf { it.size }
}

/** Gönderim geçmişi: son 200 aktarım, uygulamanın kendi klasöründe JSON olarak durur. */
object HistoryStore {
    val entries = MutableStateFlow<List<HistoryEntry>>(emptyList())
    private lateinit var file: File

    @Synchronized
    fun init(ctx: Context) {
        if (::file.isInitialized) return
        file = File(ctx.filesDir, "history.json")
        entries.value = load()
    }

    private fun load(): List<HistoryEntry> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val fa = o.getJSONArray("files")
                HistoryEntry(
                    id = o.getLong("id"),
                    time = o.getLong("time"),
                    incoming = o.getBoolean("in"),
                    peer = o.optString("peer"),
                    success = o.optBoolean("ok", true),
                    files = (0 until fa.length()).map { j ->
                        val f = fa.getJSONObject(j)
                        HistoryFile(f.getString("n"), f.optLong("s"), if (f.has("u")) f.getString("u") else null)
                    },
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(incoming: Boolean, peer: String, success: Boolean, files: List<HistoryFile>) {
        if (!::file.isInitialized || files.isEmpty()) return
        val now = System.currentTimeMillis()
        val e = HistoryEntry(now, now, incoming, peer, success, files)
        val list = (listOf(e) + entries.value).take(200)
        entries.value = list
        save(list)
    }

    @Synchronized
    fun clear() {
        entries.value = emptyList()
        save(emptyList())
    }

    private fun save(list: List<HistoryEntry>) {
        try {
            val arr = JSONArray()
            list.forEach { e ->
                val fa = JSONArray()
                e.files.forEach { f ->
                    val o = JSONObject().put("n", f.name).put("s", f.size)
                    if (f.uri != null) o.put("u", f.uri)
                    fa.put(o)
                }
                arr.put(
                    JSONObject().put("id", e.id).put("time", e.time).put("in", e.incoming)
                        .put("peer", e.peer).put("ok", e.success).put("files", fa)
                )
            }
            file.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    /** Eski bir gönderimin dosyaları hâlâ okunabiliyor mu? */
    fun readable(ctx: Context, f: HistoryFile): Boolean = try {
        val u = f.uri ?: return false
        ctx.contentResolver.openInputStream(Uri.parse(u))?.use { true } ?: false
    } catch (e: Exception) {
        false
    }
}
