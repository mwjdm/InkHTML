package com.inkhtml.app.data

import com.inkhtml.app.model.InkDocument
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

/** The application owns this queue. Closing a reader must not cancel its last write. */
internal class NoteWriteQueue(
    private val executor: Executor,
    private val write: (InkDocument) -> Unit,
    private val onError: (Exception) -> Unit
) {
    private val pending = ConcurrentHashMap<String, InkDocument>()

    fun latest(id: String): InkDocument? = pending[id]?.deepSnapshot()

    fun submit(snapshot: InkDocument) {
        val id = snapshot.docId
        pending[id] = snapshot
        executor.execute { flush(id) }
    }

    @Synchronized
    private fun flush(id: String) {
        val doc = pending[id] ?: return
        try {
            write(doc)
            // A pen-up or exit may have queued a newer version during the write.
            pending.computeIfPresent(id) { _, current -> if (current === doc) null else current }
        } catch (e: Exception) {
            // Keep the unsaved snapshot accessible to an immediate reopen.
            onError(e)
        }
    }

    @Synchronized
    fun replace(doc: InkDocument) {
        write(doc)
        pending.remove(doc.docId)
    }

    @Synchronized
    fun delete(id: String, removeFile: () -> Unit) {
        pending.remove(id)
        removeFile()
    }
}
