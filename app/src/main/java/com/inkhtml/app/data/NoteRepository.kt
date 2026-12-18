package com.inkhtml.app.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.util.concurrent.Executors
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import java.io.File
import java.util.UUID

class NoteRepository(private val context: Context) {

    private val notesDir: File by lazy {
        File(context.filesDir, "notes").apply { mkdirs() }
    }

    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    private val diskGson = Gson()
    private val writer = Executors.newSingleThreadExecutor()
    private val writes = NoteWriteQueue(writer, ::writeFile) { error ->
        Log.e("InkSave", "Note write failed", error)
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, "笔记写入失败，请检查存储空间并重新打开笔记保存", Toast.LENGTH_LONG).show()
        }
    }

    fun enqueueSave(snapshot: InkDocument) = writes.submit(snapshot)

    fun loadOrCreate(docId: String, title: String): InkDocument {
        writes.latest(docId)?.let { return it }
        val file = noteFile(docId)
        if (file.exists()) {
            val loaded = runCatching {
                gson.fromJson(file.readText(Charsets.UTF_8), InkDocument::class.java)
            }.getOrNull()
            if (loaded != null && (loaded.layers as Any?) != null && loaded.layers.isNotEmpty()) {
                return normalize(loaded)
            }
        }
        val defaultLayerId = "layer_${UUID.randomUUID().toString().take(8)}"
        return InkDocument(
            docId = docId,
            title = title,
            activeLayerId = defaultLayerId,
            layers = mutableListOf(
                InkLayer(
                    id = defaultLayerId,
                    name = "默认笔记"
                )
            )
        )
    }

    fun loadIfExists(docId: String): InkDocument? {
        writes.latest(docId)?.let { return it }
        val file = noteFile(docId)
        if (!file.exists()) return null
        return runCatching {
            gson.fromJson(file.readText(Charsets.UTF_8), InkDocument::class.java)
        }.getOrNull()?.let { normalize(it) }
    }

    fun save(doc: InkDocument) = writes.replace(doc)

    private fun writeFile(doc: InkDocument) {
        val updated = doc.copy(updatedAt = System.currentTimeMillis())
        val target = noteFile(updated.docId)
        val tmp = File(notesDir, "${updated.docId}.json.tmp")
        tmp.bufferedWriter(Charsets.UTF_8, 64 * 1024).use { diskGson.toJson(updated, it) }
        check(tmp.renameTo(target)) { "Cannot replace note file" }
    }

    fun delete(docId: String) = writes.delete(docId) { noteFile(docId).delete() }

    fun exportToJson(doc: InkDocument): String = gson.toJson(doc)

    fun importFromJson(json: String): InkDocument? {
        return runCatching {
            val parsed = gson.fromJson(json, InkDocument::class.java)
            if (parsed != null && (parsed.layers as Any?) != null && parsed.layers.isNotEmpty()) {
                normalize(parsed)
            } else null
        }.getOrNull()
    }

    @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
    private fun normalize(doc: InkDocument): InkDocument = normalizeDocument(doc)

    private fun noteFile(docId: String): File = File(notesDir, "$docId.json")

    companion object {
        @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
        fun normalizeDocument(doc: InkDocument): InkDocument {
            val safeLayers = (doc.layers as List<InkLayer>?)?.map { layer ->
                val safeStrokes = (layer.strokes as List<com.inkhtml.app.model.InkStroke>?)?.toMutableList() ?: mutableListOf()
                layer.copy(strokes = safeStrokes)
            }?.toMutableList() ?: mutableListOf()
            val safeExpansions = (doc.anchorExpansions as Map<String, com.inkhtml.app.model.AnchorExpansion>?)
                ?.toMutableMap() ?: mutableMapOf()
            val safePanelKey = (doc.lastActivePanelKey as String?) ?: ""
            val safeCanvasZoom = if (doc.lastCanvasZoom.isFinite() && doc.lastCanvasZoom in 0.25f..3.5f) {
                doc.lastCanvasZoom
            } else {
                1f
            }
            val safeDocScrollY = if (doc.lastDocScrollYCss.isFinite() && doc.lastDocScrollYCss >= 0f) {
                doc.lastDocScrollYCss
            } else {
                0f
            }
            return doc.copy(
                lastDocScrollYCss = safeDocScrollY,
                lastCanvasZoom = safeCanvasZoom,
                lastActivePanelKey = safePanelKey,
                layers = safeLayers,
                anchorExpansions = safeExpansions
            )
        }
    }
}
