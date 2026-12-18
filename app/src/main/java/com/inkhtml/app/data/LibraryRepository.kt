package com.inkhtml.app.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import com.inkhtml.app.model.DocumentItem
import com.inkhtml.app.model.DocumentType
import com.inkhtml.app.model.FullBackupBundle
import com.inkhtml.app.model.InkDocument
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class LibraryRepository(
    private val context: Context,
    private val noteRepository: NoteRepository,
    private val prefs: PreferencesStore
) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    private val indexFile: File by lazy {
        File(context.filesDir, "library_index.json")
    }

    val libraryRootDir: File by lazy {
        File(context.filesDir, "library").apply { mkdirs() }
    }

    private val thumbsDir: File by lazy {
        File(context.filesDir, "thumbs").apply { mkdirs() }
    }

    @Synchronized
    fun loadDocuments(): MutableList<DocumentItem> {
        ensureSampleDocument()
        if (!indexFile.exists()) return mutableListOf()
        val type = object : TypeToken<List<DocumentItem>>() {}.type
        val list = runCatching {
            gson.fromJson<List<DocumentItem>>(indexFile.readText(Charsets.UTF_8), type)
        }.getOrNull() ?: emptyList()
        return list.sortedByDescending { it.updatedAt }.toMutableList()
    }

    @Synchronized
    fun saveDocuments(items: List<DocumentItem>) {
        val tmp = File(context.filesDir, "library_index.json.tmp")
        tmp.writeText(gson.toJson(items), Charsets.UTF_8)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    fun getDocument(docId: String): DocumentItem? {
        return loadDocuments().firstOrNull { it.id == docId }
    }

    fun getDocumentDir(docId: String): File {
        return File(libraryRootDir, docId)
    }

    fun getThumbnailFile(docId: String): File {
        return File(thumbsDir, "$docId.png")
    }

    fun saveThumbnail(docId: String, bitmap: Bitmap) {
        runCatching {
            val file = getThumbnailFile(docId)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 85, out)
            }
        }
    }

    private fun ensureSampleDocument() {
        if (prefs.isSampleInstalled()) return
        val existing = if (indexFile.exists()) {
            val type = object : TypeToken<List<DocumentItem>>() {}.type
            runCatching {
                gson.fromJson<List<DocumentItem>>(indexFile.readText(Charsets.UTF_8), type)
            }.getOrNull() ?: emptyList()
        } else emptyList()

        val sampleId = "sample_welcome_guide"
        if (existing.none { it.id == sampleId }) {
            val docDir = File(libraryRootDir, sampleId).apply { mkdirs() }
            runCatching {
                context.assets.open("sample_interactive_notes.html").use { input ->
                    File(docDir, "index.html").outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                val item = DocumentItem(
                    id = sampleId,
                    title = "交互式 HTML 手写笔记本使用指南（示例）",
                    type = DocumentType.SAMPLE,
                    sourceUriOrUrl = "asset://sample_interactive_notes.html",
                    entryFile = "index.html",
                    htmlCandidates = listOf("index.html"),
                    favorite = true
                )
                saveDocuments(listOf(item) + existing)
            }
        }
        prefs.setSampleInstalled(true)
    }

    fun importLocalHtmlFile(uri: Uri): DocumentItem {
        val fileName = queryDisplayName(uri) ?: "未命名笔记.html"
        val title = fileName.substringBeforeLast('.', fileName)
        val docId = "doc_${UUID.randomUUID().toString().take(12)}"
        val docDir = File(libraryRootDir, docId).apply { mkdirs() }
        val target = File(docDir, "index.html")
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: error("无法读取所选 HTML 文件")

        val item = DocumentItem(
            id = docId,
            title = title,
            type = DocumentType.LOCAL_FILE,
            sourceUriOrUrl = uri.toString(),
            entryFile = "index.html",
            htmlCandidates = listOf("index.html")
        )
        val docs = loadDocuments()
        docs.add(0, item)
        saveDocuments(docs)
        return item
    }

    fun importLocalHtmlFolder(treeUri: Uri): DocumentItem {
        val tree = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("无法访问所选文件夹")
        val folderName = tree.name ?: "HTML 网页文件夹"
        val docId = "folder_${UUID.randomUUID().toString().take(12)}"
        val docDir = File(libraryRootDir, docId).apply { mkdirs() }

        val htmlFiles = mutableListOf<String>()
        copyDocumentTreeRecursive(tree, docDir, "", htmlFiles)

        if (htmlFiles.isEmpty()) {
            docDir.deleteRecursively()
            error("所选文件夹中未找到 .html / .htm 文件")
        }

        val entry = htmlFiles.firstOrNull { it.equals("index.html", ignoreCase = true) }
            ?: htmlFiles.firstOrNull { !it.contains('/') && it.endsWith(".html", ignoreCase = true) }
            ?: htmlFiles.first()

        val item = DocumentItem(
            id = docId,
            title = folderName,
            type = DocumentType.LOCAL_FOLDER,
            sourceUriOrUrl = treeUri.toString(),
            entryFile = entry,
            htmlCandidates = htmlFiles.sorted()
        )
        val docs = loadDocuments()
        docs.add(0, item)
        saveDocuments(docs)
        return item
    }

    private fun copyDocumentTreeRecursive(
        dir: DocumentFile,
        destDir: File,
        relativePrefix: String,
        htmlFiles: MutableList<String>
    ) {
        destDir.mkdirs()
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val relPath = if (relativePrefix.isEmpty()) name else "$relativePrefix/$name"
            if (child.isDirectory) {
                copyDocumentTreeRecursive(child, File(destDir, name), relPath, htmlFiles)
            } else if (child.isFile) {
                val outFile = File(destDir, name)
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                if (name.endsWith(".html", ignoreCase = true) || name.endsWith(".htm", ignoreCase = true)) {
                    htmlFiles.add(relPath)
                }
            }
        }
    }

    fun createOrOpenWebUrl(rawUrl: String, customTitle: String? = null): DocumentItem {
        val normalized = normalizeUrl(rawUrl)
        val docs = loadDocuments()
        val existing = docs.firstOrNull {
            it.type == DocumentType.WEB_URL && it.sourceUriOrUrl.equals(normalized, ignoreCase = true)
        }
        if (existing != null) {
            val updated = existing.copy(updatedAt = System.currentTimeMillis())
            updateDocument(updated)
            return updated
        }

        val hostTitle = customTitle?.takeIf { it.isNotBlank() }
            ?: Uri.parse(normalized).host?.removePrefix("www.")
            ?: "在线网页"
        val item = DocumentItem(
            id = "web_${UUID.randomUUID().toString().take(12)}",
            title = hostTitle,
            type = DocumentType.WEB_URL,
            sourceUriOrUrl = normalized
        )
        docs.add(0, item)
        saveDocuments(docs)
        return item
    }

    fun updateDocument(updated: DocumentItem) {
        val docs = loadDocuments()
        val index = docs.indexOfFirst { it.id == updated.id }
        if (index >= 0) {
            docs[index] = updated
        } else {
            docs.add(0, updated)
        }
        saveDocuments(docs)
    }

    fun updateEntryFile(docId: String, entryFile: String) {
        val doc = getDocument(docId) ?: return
        updateDocument(doc.copy(entryFile = entryFile, updatedAt = System.currentTimeMillis()))
    }

    private val previewWriter = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun enqueueStats(docId: String, strokeCount: Int, pageTitle: String?) {
        previewWriter.execute {
            runCatching { updateStrokeStats(docId, strokeCount, pageTitle) }
                .onFailure { android.util.Log.e("InkSave", "Library update failed", it) }
        }
    }

    fun enqueueThumbnail(docId: String, bitmap: Bitmap) {
        previewWriter.execute {
            try {
                if (getDocument(docId) != null) saveThumbnail(docId, bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Synchronized
    private fun updateStrokeStats(docId: String, strokeCount: Int, titleFromPage: String? = null) {
        val doc = getDocument(docId) ?: return
        val newTitle = if (!titleFromPage.isNullOrBlank() && doc.type == DocumentType.WEB_URL && doc.title == Uri.parse(doc.sourceUriOrUrl).host?.removePrefix("www.")) {
            titleFromPage.take(60)
        } else {
            doc.title
        }
        updateDocument(
            doc.copy(
                title = newTitle,
                strokeCount = strokeCount,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    fun toggleFavorite(docId: String) {
        val doc = getDocument(docId) ?: return
        updateDocument(doc.copy(favorite = !doc.favorite))
    }

    fun renameDocument(docId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        val doc = getDocument(docId) ?: return
        updateDocument(doc.copy(title = trimmed, updatedAt = System.currentTimeMillis()))
        noteRepository.loadIfExists(docId)?.let { note ->
            noteRepository.save(note.copy(title = trimmed))
        }
    }

    @Synchronized
    fun deleteDocument(docId: String) {
        val docs = loadDocuments().filterNot { it.id == docId }
        saveDocuments(docs)
        getDocumentDir(docId).deleteRecursively()
        noteRepository.delete(docId)
        getThumbnailFile(docId).delete()
    }

    fun exportFullBackupJson(): String {
        val docs = loadDocuments()
        val notesMap = mutableMapOf<String, InkDocument>()
        for (doc in docs) {
            noteRepository.loadIfExists(doc.id)?.let { notesMap[doc.id] = it }
        }
        val bundle = FullBackupBundle(
            documents = docs,
            notes = notesMap,
            stylusConfig = prefs.getStylusConfig()
        )
        return gson.toJson(bundle)
    }

    fun restoreFullBackupJson(json: String): Int {
        val bundle = gson.fromJson(json, FullBackupBundle::class.java)
            ?: error("备份文件格式无效")
        val existing = loadDocuments().associateBy { it.id }.toMutableMap()
        var restoredCount = 0
        for ((docId, note) in bundle.notes) {
            noteRepository.save(note)
            restoredCount++
            val docMeta = bundle.documents.firstOrNull { it.id == docId }
            if (docMeta != null && !existing.containsKey(docId)) {
                if (docMeta.type == DocumentType.WEB_URL) {
                    existing[docId] = docMeta
                }
            } else if (docMeta != null && existing.containsKey(docId)) {
                existing[docId] = existing[docId]!!.copy(
                    strokeCount = note.totalStrokeCount(),
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
        saveDocuments(existing.values.sortedByDescending { it.updatedAt })
        prefs.saveStylusConfig(bundle.stylusConfig)
        return restoredCount
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else null
            }
        }.getOrNull()
    }

    companion object {
        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
        }
    }
}
