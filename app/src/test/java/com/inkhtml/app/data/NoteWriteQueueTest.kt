package com.inkhtml.app.data

import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor

class NoteWriteQueueTest {
    private val jobs = ArrayDeque<Runnable>()
    private val executor = Executor { jobs.addLast(it) }
    private val doc = InkDocument(docId = "a", title = "test", activeLayerId = "l",
        layers = mutableListOf(InkLayer("l", "test")))

    @Test fun exitWinsOverAutosaveAndReopenIsIsolated() {
        val saved = mutableListOf<InkDocument>()
        val queue = NoteWriteQueue(executor, { saved.add(it) }, { throw it })
        queue.submit(doc)
        queue.submit(doc.copy(lastScrollY = 500))
        assertTrue(saved.isEmpty())
        val reopened = queue.latest("a")!!
        assertEquals(500, reopened.lastScrollY)
        reopened.layers.clear()
        while (jobs.isNotEmpty()) jobs.removeFirst().run()
        assertEquals(1, saved.single().layers.size)
        assertEquals(500, saved.single().lastScrollY)
        assertNull(queue.latest("a"))
    }

    @Test fun exitWhileWriterBusyIsNotDiscarded() {
        val saved = mutableListOf<Int>()
        lateinit var queue: NoteWriteQueue
        queue = NoteWriteQueue(executor, {
            saved.add(it.lastScrollY)
            if (it.lastScrollY == 0) queue.submit(doc.copy(lastScrollY = 10))
        }, { throw it })
        queue.submit(doc)
        jobs.removeFirst().run()
        assertEquals(10, queue.latest("a")!!.lastScrollY)
        jobs.removeFirst().run()
        assertEquals(listOf(0, 10), saved)
    }

    @Test fun deletedOrRestoredNotesAreNotOverwritten() {
        val saved = mutableListOf<String>()
        val queue = NoteWriteQueue(executor, { saved.add(it.title) }, { throw it })
        queue.submit(doc)
        queue.submit(doc.copy(docId = "b"))
        queue.delete("a") {}
        queue.replace(doc.copy(docId = "b", title = "restored"))
        while (jobs.isNotEmpty()) jobs.removeFirst().run()
        assertEquals(listOf("restored"), saved)
    }
}
