package com.inkhtml.app.ink

import com.inkhtml.app.model.InkLayer
import com.inkhtml.app.model.InkStroke

sealed interface InkAction {
    val layerId: String

    fun apply(layer: InkLayer)
    fun revert(layer: InkLayer)

    data class AddStroke(
        override val layerId: String,
        val stroke: InkStroke
    ) : InkAction {
        override fun apply(layer: InkLayer) {
            if (layer.strokes.none { it.id == stroke.id }) {
                layer.strokes.add(stroke)
            }
        }

        override fun revert(layer: InkLayer) {
            layer.strokes.removeAll { it.id == stroke.id }
        }
    }

    data class RemoveStrokes(
        override val layerId: String,
        val removed: List<Pair<Int, InkStroke>>
    ) : InkAction {
        override fun apply(layer: InkLayer) {
            val ids = removed.map { it.second.id }.toSet()
            layer.strokes.removeAll { it.id in ids }
        }

        override fun revert(layer: InkLayer) {
            for ((idx, stroke) in removed.sortedBy { it.first }) {
                if (layer.strokes.none { it.id == stroke.id }) {
                    layer.strokes.add(idx.coerceIn(0, layer.strokes.size), stroke)
                }
            }
        }
    }

    data class ReplaceStrokes(
        override val layerId: String,
        val before: List<InkStroke>,
        val after: List<InkStroke>
    ) : InkAction {
        override fun apply(layer: InkLayer) {
            layer.strokes.clear()
            layer.strokes.addAll(after)
        }

        override fun revert(layer: InkLayer) {
            layer.strokes.clear()
            layer.strokes.addAll(before)
        }
    }

    data class BatchUpdateStrokes(
        override val layerId: String,
        val beforeById: Map<String, InkStroke>,
        val afterById: Map<String, InkStroke>
    ) : InkAction {
        override fun apply(layer: InkLayer) {
            for (i in layer.strokes.indices) {
                val id = layer.strokes[i].id
                afterById[id]?.let { layer.strokes[i] = it }
            }
        }

        override fun revert(layer: InkLayer) {
            for (i in layer.strokes.indices) {
                val id = layer.strokes[i].id
                beforeById[id]?.let { layer.strokes[i] = it }
            }
        }
    }
}

class UndoManager(
    private val maxHistory: Int = 80,
    private val onHistoryChanged: () -> Unit = {}
) {
    private val undoStack = ArrayDeque<InkAction>()
    private val redoStack = ArrayDeque<InkAction>()

    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    fun record(action: InkAction) {
        undoStack.addLast(action)
        while (undoStack.size > maxHistory) {
            undoStack.removeFirst()
        }
        redoStack.clear()
        onHistoryChanged()
    }

    fun undo(layerLookup: (String) -> InkLayer?): Boolean {
        val action = undoStack.removeLastOrNull() ?: return false
        val layer = layerLookup(action.layerId)
        if (layer != null) {
            action.revert(layer)
        }
        redoStack.addLast(action)
        onHistoryChanged()
        return true
    }

    fun redo(layerLookup: (String) -> InkLayer?): Boolean {
        val action = redoStack.removeLastOrNull() ?: return false
        val layer = layerLookup(action.layerId)
        if (layer != null) {
            action.apply(layer)
        }
        undoStack.addLast(action)
        onHistoryChanged()
        return true
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        onHistoryChanged()
    }
}
