package com.inkhtml.app.ink

import com.inkhtml.app.model.DomAnchor
import com.inkhtml.app.model.InkStroke

/** Geometry before a drag, relative to the existing ancestor anchor. */
internal data class AnchorBlock(
    val owner: String, val selector: String, val x: Float, val y: Float,
    val width: Float, val height: Float, val collapsible: Boolean
)

internal fun InkStroke.refineAnchor(blocks: List<AnchorBlock>): DomAnchor? {
    val old = anchor ?: return null
    val sample = points.getOrNull(points.size / 2) ?: return null
    val x = sample.x - old.initialRectLeft
    val y = sample.y - old.initialRectTop
    val block = blocks.asSequence().filter {
        it.owner == old.selector && it.selector.isNotBlank() && it.width > 0 && it.height > 0 &&
            x in it.x..(it.x + it.width) && y in it.y..(it.y + it.height)
    }.minByOrNull { it.width * it.height } ?: return null
    // Keep the original point coordinate system even after prior reflows.
    return DomAnchor(block.selector, old.offsetX - block.x, old.offsetY - block.y,
        old.initialRectLeft + block.x, old.initialRectTop + block.y,
        block.width, block.height, block.collapsible)
}
