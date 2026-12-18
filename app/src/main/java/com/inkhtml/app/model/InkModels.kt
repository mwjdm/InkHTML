package com.inkhtml.app.model

import android.graphics.Color

enum class DocumentType {
    LOCAL_FILE,
    LOCAL_FOLDER,
    WEB_URL,
    SAMPLE
}

enum class ToolType {
    FOUNTAIN_PEN,
    BALLPOINT,
    HIGHLIGHTER,
    SHAPE,
    ERASER,
    LASSO
}

enum class ShapeType(val displayName: String) {
    LINE("直线"),
    ARROW("箭头"),
    RECTANGLE("矩形"),
    OVAL("椭圆"),
    DASHED_LINE("虚线")
}

enum class EraserMode(val displayName: String) {
    STROKE("整笔擦"),
    PARTIAL("局部擦")
}

enum class InteractionMode(val displayName: String) {
    ANNOTATE("笔写手滑"),
    BROWSE("笔可交互")
}

enum class DoubleTapAction(val displayName: String) {
    TOGGLE_PEN_ERASER("切换笔 / 橡皮"),
    CYCLE_TOOLS("轮换常用工具"),
    TOGGLE_BROWSE_MODE("切换手写 / 交互模式"),
    UNDO("撤销上一笔")
}

enum class PalmSensitivity(val displayName: String, val touchMajorThresholdPx: Float) {
    OFF("关闭", Float.MAX_VALUE),
    LOW("低（仅大面积手掌）", 80f),
    MEDIUM("中（推荐）", 48f),
    HIGH("高（严格防误触）", 30f)
}

data class DocumentItem(
    val id: String,
    val title: String,
    val type: DocumentType,
    val sourceUriOrUrl: String,
    val entryFile: String = "index.html",
    val htmlCandidates: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val strokeCount: Int = 0,
    val favorite: Boolean = false
)

data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f,
    val tilt: Float = 0f,
    val orientation: Float = 0f,
    val t: Long = 0L
)

data class DomAnchor(
    val selector: String,
    val offsetX: Float,
    val offsetY: Float,
    val initialRectLeft: Float,
    val initialRectTop: Float,
    val initialRectWidth: Float,
    val initialRectHeight: Float,
    val isCollapsible: Boolean = false
)

data class AnchorTransform(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val visible: Boolean = true
)

data class MeasuredAnchorRect(
    val selector: String,
    val left: Float,
    val top: Float,
    val visible: Boolean,
    val width: Float = 0f,
    val height: Float = 0f,
    val isCollapsible: Boolean = false,
    val baseHeight: Float = 0f,
    val isFixed: Boolean = false,
    val viewportLeft: Float = 0f,
    val viewportTop: Float = 0f,
    val isOverlay: Boolean = false,
    val measuredVisualLeft: Float = 0f,
    val measuredVisualTop: Float = 0f
)

data class AnchorExpansion(
    val extraWidth: Float = 0f,
    val extraHeight: Float = 0f,
    val isCollapsible: Boolean = false
)

data class InkStroke(
    val id: String,
    val tool: ToolType,
    val color: Int,
    val width: Float,
    val alpha: Float = 1f,
    val pressureEnabled: Boolean = true,
    val shapeType: ShapeType? = null,
    val points: List<StrokePoint>,
    val anchor: DomAnchor? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class InkLayer(
    val id: String,
    val name: String,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val routeHash: String? = null,
    val strokes: MutableList<InkStroke> = mutableListOf()
)

data class InkDocument(
    val version: Int = 1,
    val docId: String,
    val title: String,
    val activeLayerId: String,
    val autoSwitchLayerByHash: Boolean = false,
    val lastScrollX: Int = 0,
    val lastScrollY: Int = 0,
    val lastScale: Float = 1f,
    val lastDocScrollYCss: Float = 0f,
    val lastCanvasZoom: Float = 1f,
    val lastActivePanelKey: String = "",
    val lockedLayoutWidthCss: Float = 0f,
    val updatedAt: Long = System.currentTimeMillis(),
    val layers: MutableList<InkLayer> = mutableListOf(),
    val anchorExpansions: MutableMap<String, AnchorExpansion> = mutableMapOf()
) {
    fun activeLayer(): InkLayer {
        return layers.firstOrNull { it.id == activeLayerId }
            ?: layers.first()
    }

    fun totalStrokeCount(): Int = layers.sumOf { it.strokes.size }

    fun deepSnapshot(): InkDocument {
        return copy(
            layers = layers.map { layer ->
                layer.copy(strokes = layer.strokes.toMutableList())
            }.toMutableList(),
            anchorExpansions = anchorExpansions.toMutableMap()
        )
    }
}

data class StylusConfig(
    val doubleTapAction: DoubleTapAction = DoubleTapAction.TOGGLE_PEN_ERASER,
    val palmSensitivity: PalmSensitivity = PalmSensitivity.MEDIUM,
    val palmCooldownMs: Long = 350L,
    val showHoverCursor: Boolean = true,
    val showAnchorFrames: Boolean = true,
    val anchorFrameRevealStrokeCount: Int = 8,
    val allowFingerDraw: Boolean = false,
    val autoDomAnchor: Boolean = true,
    val hapticFeedback: Boolean = true,
    val desktopUserAgent: Boolean = false,
    val autoReturnFromEmptyErase: Boolean = true,
    val customDoubleTapKeyCode: Int = -1,
    val customDoubleTapScanCode: Int = -1,
    val penStability: Int = 55,
    val penSmoothing: Int = 45,
    val penSensitivity: Int = 50
)

data class FindMatchItem(
    val index: Int,
    val section: String = "",
    val snippet: String = "",
    val matchStart: Int = -1,
    val matchLength: Int = 0
)

data class FindSearchResult(
    val query: String = "",
    val total: Int = 0,
    val activeIndex: Int = -1,
    val capped: Boolean = false,
    val items: List<FindMatchItem> = emptyList()
)

data class BrushSettings(
    val activeTool: ToolType = ToolType.FOUNTAIN_PEN,
    val lastPenTool: ToolType = ToolType.FOUNTAIN_PEN,
    val penColor: Int = Color.parseColor("#1E293B"),
    val penWidth: Float = 2.8f,
    val highlighterColor: Int = Color.parseColor("#FACC15"),
    val highlighterWidth: Float = 16f,
    val highlighterStraightSnap: Boolean = false,
    val shapeType: ShapeType = ShapeType.ARROW,
    val shapeColor: Int = Color.parseColor("#2563EB"),
    val shapeWidth: Float = 2.6f,
    val pressureEnabled: Boolean = true,
    val eraserMode: EraserMode = EraserMode.STROKE,
    val eraserRadius: Float = 32f,
    val quickColors: List<Int> = listOf(
        Color.parseColor("#1E293B"), // Ink Slate
        Color.parseColor("#DC2626"), // Crimson Red
        Color.parseColor("#2563EB"), // Royal Blue
        Color.parseColor("#16A34A"), // Emerald Green
        Color.parseColor("#9333EA"), // Violet
        Color.parseColor("#EA580C")  // Warm Orange
    )
)

data class FullBackupBundle(
    val version: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val documents: List<DocumentItem>,
    val notes: Map<String, InkDocument>,
    val stylusConfig: StylusConfig
)
