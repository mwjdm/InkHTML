package com.inkhtml.app.ink

import com.inkhtml.app.model.AnchorExpansion
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoManagerTest {

    private fun sampleStroke(id: String): InkStroke {
        return InkStroke(
            id = id,
            tool = ToolType.FOUNTAIN_PEN,
            color = 0xFF000000.toInt(),
            width = 4f,
            points = listOf(StrokePoint(0f, 0f), StrokePoint(20f, 20f))
        )
    }

    @Test
    fun undoRedoAndBranchingWorkProperly() {
        val layer = InkLayer(id = "l1", name = "Default")
        val manager = UndoManager()

        val s1 = sampleStroke("s1")
        val s2 = sampleStroke("s2")
        val a1 = InkAction.AddStroke(layer.id, s1)
        val a2 = InkAction.AddStroke(layer.id, s2)

        a1.apply(layer)
        manager.record(a1)
        a2.apply(layer)
        manager.record(a2)

        assertEquals(2, layer.strokes.size)
        assertTrue(manager.canUndo)
        assertFalse(manager.canRedo)

        assertTrue(manager.undo { layer })
        assertEquals(listOf("s1"), layer.strokes.map { it.id })
        assertTrue(manager.canRedo)

        assertTrue(manager.redo { layer })
        assertEquals(listOf("s1", "s2"), layer.strokes.map { it.id })

        // Undo once and branch with a new stroke -> redo stack must clear
        assertTrue(manager.undo { layer })
        val s3 = sampleStroke("s3")
        val a3 = InkAction.AddStroke(layer.id, s3)
        a3.apply(layer)
        manager.record(a3)

        assertFalse(manager.canRedo)
        assertEquals(listOf("s1", "s3"), layer.strokes.map { it.id })
    }

    @Test
    fun deepSnapshot_isolatesLayersStrokesAndAnchorExpansionsFromMutations() {
        val layer = InkLayer(id = "l1", name = "Default", strokes = mutableListOf(sampleStroke("s1")))
        val doc = InkDocument(
            docId = "d1",
            title = "Doc",
            activeLayerId = "l1",
            layers = mutableListOf(layer),
            anchorExpansions = mutableMapOf("#card" to AnchorExpansion(extraWidth = 40f, extraHeight = 120f))
        )

        val snapshot = doc.deepSnapshot()
        layer.strokes.add(sampleStroke("s2"))
        doc.layers.add(InkLayer(id = "l2", name = "Extra"))
        doc.anchorExpansions["#card"] = AnchorExpansion(extraWidth = 300f, extraHeight = 400f)
        doc.anchorExpansions["#other"] = AnchorExpansion(extraHeight = 50f)

        assertEquals(1, snapshot.layers.size)
        assertEquals(listOf("s1"), snapshot.layers[0].strokes.map { it.id })
        assertEquals(1, snapshot.anchorExpansions.size)
        assertEquals(120f, snapshot.anchorExpansions["#card"]!!.extraHeight, 0.001f)
    }
}
