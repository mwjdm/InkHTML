package com.inkhtml.app.ink

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.inkhtml.app.model.AnchorExpansion
import com.inkhtml.app.model.BrushSettings
import com.inkhtml.app.model.DomAnchor
import com.inkhtml.app.model.EraserMode
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.MeasuredAnchorRect
import com.inkhtml.app.model.ShapeType
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import com.inkhtml.app.model.StylusConfig
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

class InkOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onDocumentModified(syncInk: Boolean = true)
        fun onDomStrokesErased(ids: Set<String>)
        fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean)
        fun onRequestDomAnchor(strokeId: String, layerId: String, samplePoints: List<Pair<Float, Float>>)
        fun onLassoSelectionChanged(hasSelection: Boolean, screenBounds: RectF?)
        fun onEraserTouchedEmptySpace()
        fun onAnchorExpansionChanged(selector: String, extraHeightCss: Float)
    }

    var listener: Listener? = null

    // Record in screen coordinates. Keep DARKEN blending against the WebView:
    // this is a display list, not an isolated bitmap or compositing layer.
    private val settledInk = RenderNode("Settled ink")
    private var inkDirty = true

    private fun invalidateInk() {
        inkDirty = true
        invalidate()
    }

    var inkDocument: InkDocument? = null
        set(value) {
            if (field?.docId != value?.docId) {
                nativeStrokeIds.clear()
                pendingAnchorStrokeIds.clear()
                uiHandler.removeCallbacks(releaseOffscreenInk)
            }
            field = value
            selectedStrokeIds.clear()
            notifyLassoChanged()
            invalidateInk()
        }

    var brushSettings: BrushSettings = BrushSettings()
        set(value) {
            field = value
            if (value.activeTool != ToolType.LASSO && selectedStrokeIds.isNotEmpty()) {
                selectedStrokeIds.clear()
                notifyLassoChanged()
            }
            invalidate()
        }

    var autoDomAnchor: Boolean = true
    var showHoverCursor: Boolean = true
    var showAnchorFrames: Boolean = true
        set(value) {
            field = value
            if (!value) {
                hideFrameChromeImmediately()
            }
            invalidate()
        }

    var anchorFrameRevealStrokeCount: Int = DEFAULT_BLUE_FRAME_STREAK_THRESHOLD
        set(value) {
            field = value.coerceIn(1, 20)
        }

    var inkVisible: Boolean = true
        set(value) {
            field = value
            invalidateInk()
        }

    var highlighterMaskMode: Boolean = false
        set(value) {
            field = value
            invalidateInk()
        }

    // Synchronized WebView viewport transform
    var webScrollX: Float = 0f
        private set
    var webScrollY: Float = 0f
        private set
    var webScale: Float = 1f
        private set
    var extraPanX: Float = 0f
        private set
    var paperLeftPx: Float = 0f
        private set
    var paperWidthPx: Float = 0f
        private set

    private val effectiveScrollX: Float
        get() = webScrollX + extraPanX - paperLeftPx

    private var layoutScrollX: Float = 0f
    private var layoutScrollY: Float = 0f
    private var hasLayoutScroll: Boolean = false
    private var baseWebScale: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)

    private var measuredAnchors: Map<String, MeasuredAnchorRect> = emptyMap()
    private var activeAnchorSelector: String? = null
    private var frameChromeVisible: Boolean = false
    private var frameChromeAlpha: Float = 0f
    private var frameFadeAnimator: ValueAnimator? = null
    private var streakAnchorSelector: String? = null
    private var streakStrokeCount: Int = 0
    private var lastStreakStrokeTimeMs: Long = 0L
    private var lastChromeScrollY: Float = 0f
    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideFrameChromeRunnable = Runnable {
        if (frameChromeVisible && resizingSelector == null) {
            hideFrameChromeImmediately()
        }
    }

    // Finger anchor-frame resize state
    private enum class ResizeAxis { NONE, HEIGHT_ONLY, BOTH }
    private var resizingSelector: String? = null
    private var resizeAxis: ResizeAxis = ResizeAxis.NONE
    private var resizeStartViewX = 0f
    private var resizeStartViewY = 0f
    private var resizeInitExtraW = 0f
    private var resizeInitExtraH = 0f
    private var lastSpacerSyncTimeMs = 0L

    lateinit var undoManager: UndoManager
        private set

    init {
        undoManager = UndoManager {
            listener?.onHistoryChanged(undoManager.canUndo, undoManager.canRedo)
        }
    }

    // Active gesture state
    var penConfig = StylusConfig()
    private var penInput: PenInput? = null
    private var activePoints = mutableListOf<StrokePoint>()
    private var isDrawingStroke = false
    private var isErasing = false
    private var eraseLayerSnapshot: List<InkStroke>? = null
    private var eraseDidModify = false
    private val eraserBounds = EraserBounds()
    private val erasedDomIds = mutableSetOf<String>()
    private val eraseOffsets = mutableMapOf<String, Triple<Float, Float, Boolean>>()
    private val noOffset = Triple(0f, 0f, true)

    // Hover cursor
    private var hoverActive = false
    private var hoverViewX = 0f
    private var hoverViewY = 0f
    private var eraserCursorActive = false
    private var eraserCursorViewX = 0f
    private var eraserCursorViewY = 0f

    // DOM-embedded native SVG ink handoff state
    private var domRenderedStrokeIds = mutableSetOf<String>()
    private var domRenderedPaperSelectors: Set<String> = emptySet()
    private val pendingAnchorStrokeIds = LinkedHashSet<String>()
    var onDomInkNeedsSync: (() -> Unit)? = null

    fun updateDomRenderedInk(strokeIds: Set<String>, paperSelectors: Set<String>) {
        if (domRenderedStrokeIds == strokeIds && domRenderedPaperSelectors == paperSelectors) return
        domRenderedStrokeIds = strokeIds.toMutableSet()
        domRenderedPaperSelectors = paperSelectors
        invalidateInk()
    }

    fun getSelectedStrokeIds(): Set<String> = selectedStrokeIds.toSet()

    // A DOM path becomes visible before its JS acknowledgement. Keep newly written
    // ink exclusively on the preview canvas until the whole stroke is out of sight.
    private val nativeStrokeIds = mutableSetOf<String>()

    fun getNativeStrokeIds(): Set<String> = nativeStrokeIds + pendingAnchorStrokeIds

    private val releaseOffscreenInk = Runnable {
        val doc = inkDocument ?: return@Runnable
        if (width <= 0 || height <= 0 || !isAttachedToWindow) return@Runnable
        val viewport = InkGeometry.FloatBounds(
            InkGeometry.toDocX(0f, webScale, effectiveScrollX),
            InkGeometry.toDocY(0f, webScale, webScrollY),
            InkGeometry.toDocX(width.toFloat(), webScale, effectiveScrollX),
            InkGeometry.toDocY(height.toFloat(), webScale, webScrollY)
        )
        val retained = mutableSetOf<String>()
        for (layer in doc.layers) {
            for (stroke in layer.strokes) {
                if (stroke.id !in nativeStrokeIds) continue
                val (dx, dy, visible) = resolveOffset(stroke)
                if (!visible || stroke.id in pendingAnchorStrokeIds || stroke.id in selectedStrokeIds ||
                    !InkGeometry.canHandOffInk(stroke, dx, dy, viewport)
                ) retained.add(stroke.id)
            }
        }
        if (nativeStrokeIds.retainAll(retained)) onDomInkNeedsSync?.invoke()
    }

    // Lasso state
    private val selectedStrokeIds = LinkedHashSet<String>()
    private var lassoPathPoints = mutableListOf<StrokePoint>()
    private var lassoMode = LassoGestureMode.NONE
    private var lassoLastDocX = 0f
    private var lassoLastDocY = 0f
    private var lassoOriginBoundsDoc: RectF? = null
    private var lassoSnapshotById: Map<String, InkStroke> = emptyMap()

    private enum class LassoGestureMode {
        NONE,
        DRAW_LOOP,
        DRAG_SELECTION,
        SCALE_SELECTION
    }

    // Paints
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val highlighterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DARKEN)
    }

    private val highlighterMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.ROUND
    }

    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val hoverPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f
        color = Color.parseColor("#64748B")
    }

    private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.parseColor("#EF4444")
    }

    private val lassoLoopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#2563EB")
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    private val selectionBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.parseColor("#2563EB")
        pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    }

    private val selectionHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#2563EB")
    }

    private val selectionHandleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.WHITE
    }

    private val marginBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F8FAFC")
    }

    private val marginDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#CBD5E1")
    }

    private val overflowPaperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#F8FAFC")
    }

    private val overflowPaperBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#CBD5E1")
    }

    private val dotGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#CBD5E1")
    }

    private val anchorFrameBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpF(1.3f)
        color = Color.parseColor("#993B82F6")
        pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
    }

    private val anchorBottomHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpF(2.6f)
        color = Color.parseColor("#E62563EB")
    }

    private val anchorCornerArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dpF(2.6f)
        color = Color.parseColor("#D92563EB")
    }

    private val anchorResetChipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#EFF6FF")
    }

    private val anchorResetTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        color = Color.parseColor("#1D4ED8")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private fun hideFrameChromeImmediately() {
        frameFadeAnimator?.cancel()
        frameFadeAnimator = null
        uiHandler.removeCallbacks(hideFrameChromeRunnable)
        val wasVisible = frameChromeVisible || frameChromeAlpha > 0.001f
        frameChromeVisible = false
        frameChromeAlpha = 0f
        if (wasVisible) invalidate()
    }

    private fun showFrameChromeTemporarily(slowFadeIn: Boolean = false) {
        lastChromeScrollY = webScrollY
        uiHandler.removeCallbacks(hideFrameChromeRunnable)
        uiHandler.postDelayed(hideFrameChromeRunnable, FRAME_CHROME_TIMEOUT_MS)
        if (!slowFadeIn) {
            frameFadeAnimator?.cancel()
            frameFadeAnimator = null
            frameChromeVisible = true
            frameChromeAlpha = 1f
            invalidate()
            return
        }
        frameChromeVisible = true
        if (frameChromeAlpha >= 0.99f) {
            invalidate()
            return
        }
        frameFadeAnimator?.cancel()
        frameFadeAnimator = ValueAnimator.ofFloat(frameChromeAlpha, 1f).apply {
            duration = 700L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                frameChromeAlpha = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun syncViewport(
        scrollX: Int,
        scrollY: Int,
        scale: Float,
        panX: Float = extraPanX,
        paperLeft: Float = paperLeftPx,
        paperWidth: Float = paperWidthPx
    ) {
        val sx = scrollX.toFloat()
        val sy = scrollY.toFloat()
        val sc = scale.coerceAtLeast(0.1f)
        if (sx != webScrollX || sy != webScrollY || sc != webScale || panX != extraPanX ||
            paperLeft != paperLeftPx || paperWidth != paperWidthPx
        ) {
            if (frameChromeVisible && resizingSelector == null && abs(sy - lastChromeScrollY) > dpF(28f)) {
                hideFrameChromeImmediately()
            }
            webScrollX = sx
            webScrollY = sy
            webScale = sc
            extraPanX = panX
            paperLeftPx = paperLeft
            paperWidthPx = paperWidth
            if (nativeStrokeIds.isNotEmpty()) {
                uiHandler.removeCallbacks(releaseOffscreenInk)
                uiHandler.postDelayed(releaseOffscreenInk, 200L)
            }
            if (selectedStrokeIds.isNotEmpty()) {
                notifyLassoChanged()
            }
            invalidateInk()
        }
    }

    fun updateLayoutScroll(lx: Float, ly: Float) {
        if (hasLayoutScroll && layoutScrollX == lx && layoutScrollY == ly) return
        layoutScrollX = lx
        layoutScrollY = ly
        hasLayoutScroll = true
        if (measuredAnchors.values.any { it.visible && it.isFixed }) {
            invalidateInk()
        }
    }

    fun updateBaseScale(scale: Float) {
        val next = scale.coerceAtLeast(0.1f)
        if (next == baseWebScale) return
        baseWebScale = next
        invalidateInk()
    }

    fun syncViewportImmediate(
        scrollX: Int,
        scrollY: Int,
        scale: Float,
        panX: Float = extraPanX,
        paperLeft: Float = paperLeftPx,
        paperWidth: Float = paperWidthPx
    ) {
        if (webScrollX == scrollX.toFloat() && webScrollY == scrollY.toFloat() &&
            webScale == scale.coerceAtLeast(0.1f) && extraPanX == panX &&
            paperLeftPx == paperLeft && paperWidthPx == paperWidth) return
        inkDirty = true
        webScrollX = scrollX.toFloat()
        webScrollY = scrollY.toFloat()
        webScale = scale.coerceAtLeast(0.1f)
        extraPanX = panX
        paperLeftPx = paperLeft
        paperWidthPx = paperWidth
    }

    fun updateMeasuredAnchors(rects: Map<String, MeasuredAnchorRect>) {
        if (measuredAnchors == rects) return
        measuredAnchors = rects
        invalidateInk()
    }

    private fun orderedVisibleExpandedSelectors(doc: InkDocument): List<String> {
        val list = mutableListOf<String>()
        for ((selector, exp) in doc.anchorExpansions) {
            val rect = measuredAnchors[selector] ?: continue
            if (!rect.visible || rect.width <= 1f) continue
            val needsPaper = if (rect.isOverlay) (exp.extraWidth > 2f || exp.extraHeight > 2f) else (exp.extraWidth > 2f)
            if (!needsPaper) continue
            if (selector != activeAnchorSelector) {
                list.add(selector)
            }
        }
        val active = activeAnchorSelector
        if (active != null) {
            val exp = doc.anchorExpansions[active]
            val rect = measuredAnchors[active]
            if (exp != null && rect != null && rect.visible && rect.width > 1f) {
                val needsPaper = if (rect.isOverlay) (exp.extraWidth > 2f || exp.extraHeight > 2f) else (exp.extraWidth > 2f)
                if (needsPaper) {
                    list.add(active)
                }
            }
        }
        return list
    }

    private fun resolveEffectiveTopLeft(rect: MeasuredAnchorRect): Pair<Float, Float> {
        if (!rect.isFixed) return rect.left to rect.top
        val s = webScale.coerceAtLeast(0.1f)
        val isZoomed = webScale > baseWebScale * 1.03f
        val curLayoutX = if (isZoomed && hasLayoutScroll) layoutScrollX else (webScrollX / s)
        val curLayoutY = if (isZoomed && hasLayoutScroll) layoutScrollY else (webScrollY / s)
        return (rect.left + (curLayoutX - rect.measuredVisualLeft)) to
            (rect.top + (curLayoutY - rect.measuredVisualTop))
    }

    private fun findActiveOverlaySelectorAt(docX: Float, docY: Float): String? {
        val doc = inkDocument
        for (ov in measuredAnchors.values) {
            if (!ov.visible || !ov.isOverlay || ov.width <= 1f || ov.height <= 1f) continue
            val exp = doc?.anchorExpansions?.get(ov.selector) ?: AnchorExpansion()
            val (effLeft, effTop) = resolveEffectiveTopLeft(ov)
            val right = effLeft + ov.width + exp.extraWidth
            val bottom = effTop + ov.height + exp.extraHeight
            if (docX in effLeft..right && docY in effTop..bottom) {
                return ov.selector
            }
        }
        return null
    }

    private fun findOverflowCoverSelectorAt(docX: Float, docY: Float): String? {
        val doc = inkDocument ?: return null
        val ordered = orderedVisibleExpandedSelectors(doc)
        for (selector in ordered.asReversed()) {
            val exp = doc.anchorExpansions[selector] ?: continue
            val rect = measuredAnchors[selector] ?: continue
            val (effLeft, effTop) = resolveEffectiveTopLeft(rect)
            val baseH = if (rect.baseHeight > 1f) rect.baseHeight else rect.height
            val fullH = max(rect.height, baseH + exp.extraHeight)
            val origH = if (rect.isOverlay) rect.height else fullH
            val inOrig = docX in effLeft..(effLeft + rect.width) &&
                docY in effTop..(effTop + origH)
            if (inOrig) continue
            val inFull = docX in effLeft..(effLeft + rect.width + exp.extraWidth) &&
                docY in effTop..(effTop + fullH)
            if (inFull) return selector
        }
        return null
    }

    private fun findExpandedAnchorContaining(docX: Float, docY: Float): Pair<String, MeasuredAnchorRect>? {
        val doc = inkDocument ?: return null
        val orderedSelectors = buildList {
            activeAnchorSelector?.let { add(it) }
            addAll(doc.anchorExpansions.keys)
        }.distinct()

        for (selector in orderedSelectors) {
            val exp = doc.anchorExpansions[selector] ?: continue
            if (exp.extraWidth <= 2f && exp.extraHeight <= 2f) continue
            val rect = measuredAnchors[selector] ?: continue
            if (!rect.visible) continue
            val (effLeft, effTop) = resolveEffectiveTopLeft(rect)
            val baseH = if (rect.baseHeight > 1f) rect.baseHeight else rect.height
            val fullH = max(rect.height, baseH + exp.extraHeight)
            val origRight = effLeft + rect.width
            val origBottom = effTop + baseH
            val fullRight = effLeft + rect.width + exp.extraWidth
            val fullBottom = effTop + fullH
            val inFull = docX in effLeft..fullRight && docY in effTop..fullBottom
            if (!inFull) continue
            // Only short-circuit inside expanded overflow margins so overlays on top of an expanded card still resolve properly
            val inOverflowRegion = (exp.extraWidth > 2f && docX > origRight) ||
                (exp.extraHeight > 2f && docY > origBottom)
            if (inOverflowRegion) {
                return selector to rect
            }
        }
        return null
    }

    fun tryHandleAnchorFrameFingerTouch(event: MotionEvent): Boolean {
        val doc = inkDocument ?: return false
        if (!inkVisible) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val frameEntries = collectDisplayableFrameSelectors(doc)
                val hitSlop = dpF(32f)
                for (selector in frameEntries.asReversed()) {
                    val rect = measuredAnchors[selector] ?: continue
                    if (!rect.visible || rect.width <= 1f) continue
                    val exp = doc.anchorExpansions[selector] ?: AnchorExpansion()
                    val isExpanded = exp.extraWidth > 2f || exp.extraHeight > 2f
                    if (!frameChromeVisible && !isExpanded) continue
                    val full = computeExpandedViewRect(rect, exp)

                    // 1. Reset chip at top-right if expanded (only when chrome is visible)
                    if (isExpanded && frameChromeVisible) {
                        val chipRect = computeResetChipRect(full)
                        val expandedTouchChip = RectF(
                            chipRect.left - dpF(8f),
                            chipRect.top - dpF(8f),
                            chipRect.right + dpF(8f),
                            chipRect.bottom + dpF(8f)
                        )
                        if (expandedTouchChip.contains(event.x, event.y)) {
                            invalidateInk()
                            doc.anchorExpansions.remove(selector)
                            listener?.onAnchorExpansionChanged(selector, 0f)
                            listener?.onDocumentModified()
                            showFrameChromeTemporarily()
                            return true
                        }
                    }

                    // 2. Corner handle (width + height)
                    if (hypot(event.x - full.right, event.y - full.bottom) <= hitSlop) {
                        resizingSelector = selector
                        resizeAxis = ResizeAxis.BOTH
                        resizeStartViewX = event.x
                        resizeStartViewY = event.y
                        resizeInitExtraW = exp.extraWidth
                        resizeInitExtraH = exp.extraHeight
                        activeAnchorSelector = selector
                        invalidateInk()
                        showFrameChromeTemporarily()
                        return true
                    }

                    // 3. Bottom-center handle (height)
                    val bottomCenterX = (full.left + full.right) * 0.5f
                    if (hypot(event.x - bottomCenterX, event.y - full.bottom) <= hitSlop) {
                        resizingSelector = selector
                        resizeAxis = ResizeAxis.HEIGHT_ONLY
                        resizeStartViewX = event.x
                        resizeStartViewY = event.y
                        resizeInitExtraW = exp.extraWidth
                        resizeInitExtraH = exp.extraHeight
                        activeAnchorSelector = selector
                        invalidateInk()
                        showFrameChromeTemporarily()
                        return true
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val selector = resizingSelector ?: return false
                val rect = measuredAnchors[selector]
                val dxCss = (event.x - resizeStartViewX) / webScale.coerceAtLeast(0.25f)
                val dyCss = (event.y - resizeStartViewY) / webScale.coerceAtLeast(0.25f)
                val newW = if (resizeAxis == ResizeAxis.BOTH) {
                    (resizeInitExtraW + dxCss).coerceIn(0f, 900f)
                } else {
                    resizeInitExtraW
                }
                val newH = (resizeInitExtraH + dyCss).coerceIn(0f, 1600f)
                val prevExp = doc.anchorExpansions[selector]
                val collapsible = prevExp?.isCollapsible ?: rect?.isCollapsible ?: false
                doc.anchorExpansions[selector] = AnchorExpansion(
                    extraWidth = newW,
                    extraHeight = newH,
                    isCollapsible = collapsible
                )
                val now = SystemClock.uptimeMillis()
                if (now - lastSpacerSyncTimeMs >= 24L) {
                    lastSpacerSyncTimeMs = now
                    listener?.onAnchorExpansionChanged(selector, newH)
                }
                invalidateInk()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val selector = resizingSelector ?: return false
                val exp = doc.anchorExpansions[selector]
                val finalH = if (exp != null && exp.extraWidth < 4f && exp.extraHeight < 4f) {
                    doc.anchorExpansions.remove(selector)
                    0f
                } else {
                    exp?.extraHeight ?: 0f
                }
                resizingSelector = null
                resizeAxis = ResizeAxis.NONE
                invalidateInk()
                listener?.onAnchorExpansionChanged(selector, finalH)
                listener?.onDocumentModified()
                showFrameChromeTemporarily()
                return true
            }
        }
        return false
    }

    private fun collectDisplayableFrameSelectors(doc: InkDocument): List<String> {
        val list = LinkedHashSet<String>()
        for ((sel, exp) in doc.anchorExpansions) {
            if (exp.extraWidth > 2f || exp.extraHeight > 2f) {
                list.add(sel)
            }
        }
        if (showAnchorFrames) {
            activeAnchorSelector?.let { list.add(it) }
        }
        return list.toList()
    }

    private fun computeOrigViewRect(rect: MeasuredAnchorRect, exp: AnchorExpansion): RectF {
        val (effLeft, effTop) = resolveEffectiveTopLeft(rect)
        val baseH = if (rect.baseHeight > 1f) rect.baseHeight else rect.height
        val fullH = max(rect.height, baseH + exp.extraHeight)
        val origH = if (rect.isOverlay) rect.height else fullH
        val l = InkGeometry.toViewX(effLeft, webScale, effectiveScrollX)
        val t = InkGeometry.toViewY(effTop, webScale, webScrollY)
        val r = InkGeometry.toViewX(effLeft + rect.width, webScale, effectiveScrollX)
        val b = InkGeometry.toViewY(effTop + origH, webScale, webScrollY)
        return RectF(l, t, r, b)
    }

    private fun computeExpandedViewRect(rect: MeasuredAnchorRect, exp: AnchorExpansion): RectF {
        val (effLeft, effTop) = resolveEffectiveTopLeft(rect)
        val baseH = if (rect.baseHeight > 1f) rect.baseHeight else rect.height
        val fullH = max(rect.height, baseH + exp.extraHeight)
        val l = InkGeometry.toViewX(effLeft, webScale, effectiveScrollX)
        val t = InkGeometry.toViewY(effTop, webScale, webScrollY)
        val r = InkGeometry.toViewX(effLeft + rect.width + exp.extraWidth, webScale, effectiveScrollX)
        val b = InkGeometry.toViewY(effTop + fullH, webScale, webScrollY)
        return RectF(l, t, r, b)
    }

    private fun computeResetChipRect(fullViewRect: RectF): RectF {
        val w = dpF(46f)
        val h = dpF(22f)
        val right = fullViewRect.right - dpF(8f)
        val top = fullViewRect.top + dpF(8f)
        return RectF(right - w, top, right, top + h)
    }

    private fun dpF(dp: Float): Float = dp * resources.displayMetrics.density

    fun attachAnchorToStroke(strokeId: String, layerId: String, anchor: DomAnchor) {
        val doc = inkDocument ?: return
        val layer = doc.layers.firstOrNull { it.id == layerId } ?: return
        val index = layer.strokes.indexOfFirst { it.id == strokeId }
        if (index < 0) return

        val stroke = layer.strokes[index]
        val strokeBounds = InkGeometry.computeRawBounds(stroke)
        var effectiveAnchor = anchor
        // New strokes stay native until offscreen. Only changes to previously
        // handed-off strokes can affect the existing SVG payload.
        var syncInk = strokeId !in nativeStrokeIds

        if (!anchor.isCollapsible && !anchor.selector.contains("summary", ignoreCase = true)) {
            // Inherit nearby collapsible-card anchor when a stroke overflows or sits just outside the border
            val nearbyCollapsible = layer.strokes
                .asReversed()
                .firstOrNull { other ->
                    val otherSel = other.anchor?.selector
                    other.id != strokeId &&
                        otherSel != null &&
                        other.anchor.isCollapsible &&
                        measuredAnchors[otherSel]?.visible != false &&
                        abs(stroke.createdAt - other.createdAt) <= CLUSTER_TIME_WINDOW_MS &&
                        InkGeometry.boundsDistance(strokeBounds, InkGeometry.computeRawBounds(other)) <= CLUSTER_DISTANCE_CSS_PX
                }
            if (nearbyCollapsible?.anchor != null) {
                effectiveAnchor = nearbyCollapsible.anchor
            }
        } else if (anchor.isCollapsible) {
            // Upgrade immediately preceding nearby non-collapsible strokes of the same character/cluster
            for (i in layer.strokes.indices) {
                val other = layer.strokes[i]
                val otherAnchor = other.anchor
                if (other.id != strokeId &&
                    otherAnchor != null &&
                    !otherAnchor.isCollapsible &&
                    !otherAnchor.selector.contains("summary", ignoreCase = true) &&
                    !otherAnchor.selector.contains("@@") &&
                    abs(stroke.createdAt - other.createdAt) <= CLUSTER_TIME_WINDOW_MS &&
                    InkGeometry.boundsDistance(strokeBounds, InkGeometry.computeRawBounds(other)) <= CLUSTER_DISTANCE_CSS_PX
                ) {
                    if (other.id !in nativeStrokeIds) syncInk = true
                    layer.strokes[i] = other.copy(anchor = anchor)
                }
            }
        }

        pendingAnchorStrokeIds.remove(strokeId)
        layer.strokes[index] = stroke.copy(anchor = effectiveAnchor)

        val now = System.currentTimeMillis()
        val sel = effectiveAnchor.selector
        val isSameStreak = (sel == streakAnchorSelector) && (now - lastStreakStrokeTimeMs <= BLUE_FRAME_STREAK_WINDOW_MS)
        if (isSameStreak) {
            streakStrokeCount += 1
        } else {
            if (sel != activeAnchorSelector) {
                hideFrameChromeImmediately()
            }
            streakAnchorSelector = sel
            streakStrokeCount = 1
        }
        lastStreakStrokeTimeMs = now
        activeAnchorSelector = sel
        invalidateInk()
        listener?.onDocumentModified(syncInk)

        val exp = doc.anchorExpansions[sel]
        val isAlreadyExpanded = exp != null && (exp.extraWidth > 2f || exp.extraHeight > 2f)
        if (streakStrokeCount > anchorFrameRevealStrokeCount || isAlreadyExpanded) {
            showFrameChromeTemporarily(slowFadeIn = true)
        }
    }

    private fun buildAnchorSamplePoints(points: List<StrokePoint>): List<Pair<Float, Float>> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return listOf(points[0].x to points[0].y)
        val indices = linkedSetOf(
            0,
            (points.size - 1) / 4,
            (points.size - 1) / 2,
            ((points.size - 1) * 3) / 4,
            points.lastIndex
        )
        return indices.map { idx -> points[idx].x to points[idx].y }
    }

    fun updateHover(active: Boolean, viewX: Float, viewY: Float) {
        if (!showHoverCursor && !active) return
        hoverActive = active && showHoverCursor
        hoverViewX = viewX
        hoverViewY = viewY
        invalidate()
    }

    fun handleStylusTouch(event: MotionEvent, forceEraser: Boolean = false): Boolean {
        val tool = if (forceEraser) ToolType.ERASER else brushSettings.activeTool
        val layer = inkDocument?.activeLayer() ?: return false
        if (layer.locked) return true

        val docX = InkGeometry.toDocX(event.x, webScale, effectiveScrollX)
        val docY = InkGeometry.toDocY(event.y, webScale, webScrollY)

        return when (tool) {
            ToolType.ERASER -> handleEraserTouch(event, layer, docX, docY, forceEraser)
            ToolType.LASSO -> handleLassoTouch(event, layer, docX, docY)
            ToolType.SHAPE -> handleShapeTouch(event, layer, docX, docY)
            ToolType.FOUNTAIN_PEN, ToolType.BALLPOINT, ToolType.HIGHLIGHTER -> {
                handleFreehandTouch(event, layer, tool)
            }
        }
    }

    private fun handleFreehandTouch(event: MotionEvent, layer: InkLayer, tool: ToolType): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hoverActive = false
                isDrawingStroke = true
                activePoints = mutableListOf()
                penInput = if (tool == ToolType.HIGHLIGHTER) null else PenInput(
                    penConfig, webScale, resources.displayMetrics.density,
                    tool == ToolType.FOUNTAIN_PEN && brushSettings.pressureEnabled
                )
                appendFilteredPoint(extractPoint(event, -1), tool)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDrawingStroke) return false
                for (h in 0 until event.historySize) {
                    appendFilteredPoint(extractPoint(event, h), tool)
                }
                appendFilteredPoint(extractPoint(event, -1), tool)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDrawingStroke) return false
                isDrawingStroke = false
                for (h in 0 until event.historySize) {
                    appendFilteredPoint(extractPoint(event, h), tool)
                }
                appendFilteredPoint(extractPoint(event, -1), tool, ending = true)
                penInput = null

                if (activePoints.isNotEmpty()) {
                    val finalPoints = if (tool == ToolType.HIGHLIGHTER && brushSettings.highlighterStraightSnap && activePoints.size >= 2) {
                        val start = activePoints.first()
                        val end = InkGeometry.snapLineEndpoint(start, activePoints.last(), 8f)
                        listOf(start, end)
                    } else {
                        activePoints.toList()
                    }
                    val color = if (tool == ToolType.HIGHLIGHTER) brushSettings.highlighterColor else brushSettings.penColor
                    val width = if (tool == ToolType.HIGHLIGHTER) brushSettings.highlighterWidth else brushSettings.penWidth
                    val alpha = if (tool == ToolType.HIGHLIGHTER) 0.36f else 1f
                    val strokeId = "stk_${UUID.randomUUID().toString().take(10)}"
                    val stroke = InkStroke(
                        id = strokeId,
                        tool = tool,
                        color = color,
                        width = width,
                        alpha = alpha,
                        pressureEnabled = brushSettings.pressureEnabled && tool == ToolType.FOUNTAIN_PEN,
                        points = finalPoints
                    )
                    nativeStrokeIds.add(strokeId)
                    val action = InkAction.AddStroke(layer.id, stroke)
                    action.apply(layer)
                    undoManager.record(action)

                    if (autoDomAnchor) {
                        val firstPt = finalPoints.first()
                        val expandedHit = findExpandedAnchorContaining(firstPt.x, firstPt.y)
                        if (expandedHit != null) {
                            val (sel, rect) = expandedHit
                            val exp = inkDocument?.anchorExpansions?.get(sel)
                            val anchor = DomAnchor(
                                selector = sel,
                                offsetX = firstPt.x - rect.left,
                                offsetY = firstPt.y - rect.top,
                                initialRectLeft = rect.left,
                                initialRectTop = rect.top,
                                initialRectWidth = rect.width,
                                initialRectHeight = rect.height,
                                isCollapsible = (exp?.isCollapsible == true) || rect.isCollapsible
                            )
                            attachAnchorToStroke(strokeId, layer.id, anchor)
                        } else {
                            // Hold stroke on native overlay until anchor resolves (~10ms) to avoid double DOM mount flicker
                            pendingAnchorStrokeIds.add(strokeId)
                            uiHandler.postDelayed({
                                if (pendingAnchorStrokeIds.remove(strokeId)) {
                                    invalidateInk()
                                }
                            }, 240L)
                            listener?.onDocumentModified(syncInk = false)
                            listener?.onRequestDomAnchor(strokeId, layer.id, buildAnchorSamplePoints(finalPoints))
                        }
                    } else {
                        listener?.onDocumentModified(syncInk = false)
                    }
                }
                activePoints.clear()
                invalidateInk()
            }
        }
        return true
    }

    private fun appendFilteredPoint(pt: StrokePoint, tool: ToolType, ending: Boolean = false) {
        penInput?.let {
            it.append(activePoints, pt, ending)
            return
        }
        if (tool == ToolType.HIGHLIGHTER && brushSettings.highlighterStraightSnap && activePoints.size >= 2) {
            activePoints[1] = InkGeometry.snapLineEndpoint(activePoints[0], pt, 8f)
            return
        }
        val prev = activePoints.lastOrNull()
        if (prev == null) {
            activePoints.add(pt)
            return
        }
        val minDistDoc = if (tool == ToolType.HIGHLIGHTER) {
            max(2.5f, brushSettings.highlighterWidth * 0.22f)
        } else {
            1.2f / webScale.coerceAtLeast(0.5f)
        }
        if (hypot(pt.x - prev.x, pt.y - prev.y) >= minDistDoc) {
            activePoints.add(pt)
        }
    }

    private fun handleShapeTouch(event: MotionEvent, layer: InkLayer, docX: Float, docY: Float): Boolean {
        val pt = StrokePoint(x = docX, y = docY, pressure = event.pressure, t = event.eventTime)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hoverActive = false
                isDrawingStroke = true
                activePoints = mutableListOf(pt, pt)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDrawingStroke || activePoints.isEmpty()) return false
                val start = activePoints.first()
                val end = if (brushSettings.shapeType == ShapeType.LINE ||
                    brushSettings.shapeType == ShapeType.ARROW ||
                    brushSettings.shapeType == ShapeType.DASHED_LINE
                ) {
                    InkGeometry.snapLineEndpoint(start, pt, 6f)
                } else {
                    pt
                }
                if (activePoints.size == 1) activePoints.add(end) else activePoints[1] = end
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDrawingStroke) return false
                isDrawingStroke = false
                if (activePoints.size >= 2) {
                    val start = activePoints.first()
                    val end = activePoints.last()
                    if (hypot(end.x - start.x, end.y - start.y) >= 4f) {
                        val strokeId = "stk_${UUID.randomUUID().toString().take(10)}"
                        val stroke = InkStroke(
                            id = strokeId,
                            tool = ToolType.SHAPE,
                            color = brushSettings.shapeColor,
                            width = brushSettings.shapeWidth,
                            alpha = 1f,
                            pressureEnabled = false,
                            shapeType = brushSettings.shapeType,
                            points = listOf(start, end)
                        )
                        nativeStrokeIds.add(strokeId)
                        val action = InkAction.AddStroke(layer.id, stroke)
                        action.apply(layer)
                        undoManager.record(action)
                        if (autoDomAnchor) {
                            val expandedHit = findExpandedAnchorContaining(start.x, start.y)
                            if (expandedHit != null) {
                                val (sel, rect) = expandedHit
                                val exp = inkDocument?.anchorExpansions?.get(sel)
                                val anchor = DomAnchor(
                                    selector = sel,
                                    offsetX = start.x - rect.left,
                                    offsetY = start.y - rect.top,
                                    initialRectLeft = rect.left,
                                    initialRectTop = rect.top,
                                    initialRectWidth = rect.width,
                                    initialRectHeight = rect.height,
                                    isCollapsible = (exp?.isCollapsible == true) || rect.isCollapsible
                                )
                                attachAnchorToStroke(strokeId, layer.id, anchor)
                            } else {
                                pendingAnchorStrokeIds.add(strokeId)
                                uiHandler.postDelayed({
                                    if (pendingAnchorStrokeIds.remove(strokeId)) {
                                        invalidateInk()
                                    }
                                }, 240L)
                                listener?.onDocumentModified(syncInk = false)
                                listener?.onRequestDomAnchor(
                                    strokeId,
                                    layer.id,
                                    listOf(
                                        start.x to start.y,
                                        ((start.x + end.x) * 0.5f) to ((start.y + end.y) * 0.5f),
                                        end.x to end.y
                                    )
                                )
                            }
                        } else {
                            listener?.onDocumentModified(syncInk = false)
                        }
                    }
                }
                activePoints.clear()
                invalidateInk()
            }
        }
        return true
    }

    private fun handleEraserTouch(
        event: MotionEvent,
        layer: InkLayer,
        docX: Float,
        docY: Float,
        forceEraser: Boolean
    ): Boolean {
        val eraserRadiusDoc = brushSettings.eraserRadius / webScale.coerceAtLeast(0.25f)
        // All historical samples in one input event see the same measured anchors.
        eraseOffsets.clear()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hoverActive = false
                eraserBounds.clear()
                isErasing = true
                eraserCursorActive = true
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                eraseLayerSnapshot = layer.strokes.toList()
                eraseDidModify = false
                eraseAt(layer, docX, docY, eraserRadiusDoc)
                invalidateInk()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isErasing) return false
                eraserCursorViewX = event.x
                eraserCursorViewY = event.y
                for (h in 0 until event.historySize) {
                    val hx = InkGeometry.toDocX(event.getHistoricalX(h), webScale, effectiveScrollX)
                    val hy = InkGeometry.toDocY(event.getHistoricalY(h), webScale, webScrollY)
                    eraseAt(layer, hx, hy, eraserRadiusDoc)
                }
                eraseAt(layer, docX, docY, eraserRadiusDoc)
                invalidateInk()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isErasing) return false
                eraserBounds.clear()
                isErasing = false
                eraserCursorActive = false
                val before = eraseLayerSnapshot
                val didModify = eraseDidModify
                if (didModify && before != null) {
                    undoManager.record(
                        InkAction.ReplaceStrokes(
                            layerId = layer.id,
                            before = before,
                            after = layer.strokes.toList()
                        )
                    )
                    listener?.onDocumentModified(syncInk = false)
                } else if (event.actionMasked == MotionEvent.ACTION_UP && !didModify && !forceEraser) {
                    listener?.onEraserTouchedEmptySpace()
                }
                eraseLayerSnapshot = null
                eraseDidModify = false
                invalidateInk()
            }
        }
        if (erasedDomIds.isNotEmpty()) {
            for (id in erasedDomIds) domRenderedStrokeIds.remove(id)
            listener?.onDomStrokesErased(erasedDomIds)
            erasedDomIds.clear()
        }
        return true
    }

    private fun eraseAt(layer: InkLayer, docX: Float, docY: Float, radiusDoc: Float) {
        val overlaySelector = findActiveOverlaySelectorAt(docX, docY)
        val rawOverlaySel = overlaySelector?.substringBefore("@@")
        val coverSelector = if (overlaySelector == null) findOverflowCoverSelectorAt(docX, docY) else null
        val wholeStroke = brushSettings.eraserMode == EraserMode.STROKE

        // Iterate backwards so replacing a hit never shifts an untested stroke.
        for (index in layer.strokes.lastIndex downTo 0) {
            val stroke = layer.strokes[index]
            val sel = stroke.anchor?.selector
            val offset = if (sel == null) noOffset else eraseOffsets.getOrPut(sel) {
                val rect = measuredAnchors[sel]
                if (rect == null) noOffset else {
                    val (left, top) = resolveEffectiveTopLeft(rect)
                    Triple(left, top, rect.visible)
                }
            }
            if (!offset.third) continue
            val anchor = stroke.anchor
            val dx = if (offset === noOffset || anchor == null) 0f else offset.first - anchor.initialRectLeft
            val dy = if (offset === noOffset || anchor == null) 0f else offset.second - anchor.initialRectTop
            if (!eraserBounds.mayHit(stroke, docX, docY, radiusDoc, dx, dy)) continue
            if (overlaySelector != null) {
                if (sel != overlaySelector && sel != rawOverlaySel) continue
            } else {
                if (sel != null && measuredAnchors.values.any {
                    it.visible && it.isOverlay && (it.selector == sel || it.selector.substringBefore("@@") == sel)
                }) continue
                if (coverSelector != null && sel != coverSelector) continue
            }

            val parts = if (wholeStroke) {
                if (!InkGeometry.hitTestStroke(stroke, docX, docY, radiusDoc, dx, dy)) continue
                emptyList()
            } else {
                val split = InkGeometry.splitStrokeByEraser(stroke, docX, docY, radiusDoc, dx, dy)
                if (split.size == 1 && split[0].id == stroke.id && split[0].points.size == stroke.points.size) continue
                split
            }
            if (stroke.id !in nativeStrokeIds) erasedDomIds.add(stroke.id)
            layer.strokes.removeAt(index)
            if (parts.isNotEmpty()) {
                layer.strokes.addAll(index, parts)
                // Keep cut ends on the canvas just like freshly written ink.
                for (part in parts) nativeStrokeIds.add(part.id)
            }
            eraseDidModify = true
        }
    }

    private fun handleLassoTouch(event: MotionEvent, layer: InkLayer, docX: Float, docY: Float): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hoverActive = false
                val currentBoundsDoc = getSelectedBoundsDoc(layer)
                if (currentBoundsDoc != null) {
                    val handleViewX = InkGeometry.toViewX(currentBoundsDoc.right, webScale, effectiveScrollX)
                    val handleViewY = InkGeometry.toViewY(currentBoundsDoc.bottom, webScale, webScrollY)
                    if (hypot(event.x - handleViewX, event.y - handleViewY) <= 36f) {
                        lassoMode = LassoGestureMode.SCALE_SELECTION
                        lassoOriginBoundsDoc = RectF(currentBoundsDoc)
                        lassoSnapshotById = layer.strokes
                            .filter { it.id in selectedStrokeIds }
                            .associateBy { it.id }
                        lassoLastDocX = docX
                        lassoLastDocY = docY
                        return true
                    }
                    if (currentBoundsDoc.contains(docX, docY)) {
                        lassoMode = LassoGestureMode.DRAG_SELECTION
                        lassoSnapshotById = layer.strokes
                            .filter { it.id in selectedStrokeIds }
                            .associateBy { it.id }
                        lassoLastDocX = docX
                        lassoLastDocY = docY
                        return true
                    }
                }

                // Start a fresh lasso loop
                selectedStrokeIds.clear()
                notifyLassoChanged()
                lassoMode = LassoGestureMode.DRAW_LOOP
                lassoPathPoints = mutableListOf(StrokePoint(docX, docY))
                invalidateInk()
            }
            MotionEvent.ACTION_MOVE -> {
                when (lassoMode) {
                    LassoGestureMode.DRAW_LOOP -> {
                        val last = lassoPathPoints.lastOrNull()
                        if (last == null || hypot(docX - last.x, docY - last.y) > 2f) {
                            lassoPathPoints.add(StrokePoint(docX, docY))
                            invalidateInk()
                        }
                    }
                    LassoGestureMode.DRAG_SELECTION -> {
                        val deltaX = docX - lassoLastDocX
                        val deltaY = docY - lassoLastDocY
                        lassoLastDocX = docX
                        lassoLastDocY = docY
                        for (i in layer.strokes.indices) {
                            val s = layer.strokes[i]
                            if (s.id in selectedStrokeIds) {
                                layer.strokes[i] = InkGeometry.translateStroke(s, deltaX, deltaY)
                            }
                        }
                        notifyLassoChanged()
                        invalidateInk()
                    }
                    LassoGestureMode.SCALE_SELECTION -> {
                        val origin = lassoOriginBoundsDoc ?: return true
                        val originDiag = hypot(origin.width(), origin.height()).coerceAtLeast(20f)
                        val curDiag = hypot(docX - origin.left, docY - origin.top).coerceAtLeast(12f)
                        val factor = (curDiag / originDiag).coerceIn(0.3f, 3.5f)
                        val pivotX = origin.left
                        val pivotY = origin.top
                        for (i in layer.strokes.indices) {
                            val s = layer.strokes[i]
                            val snap = lassoSnapshotById[s.id]
                            if (snap != null) {
                                layer.strokes[i] = InkGeometry.scaleStroke(snap, pivotX, pivotY, factor)
                            }
                        }
                        notifyLassoChanged()
                        invalidateInk()
                    }
                    LassoGestureMode.NONE -> Unit
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                when (lassoMode) {
                    LassoGestureMode.DRAW_LOOP -> {
                        if (lassoPathPoints.size >= 3) {
                            for (stroke in layer.strokes) {
                                val (dx, dy, visible) = resolveOffset(stroke)
                                if (!visible) continue
                                if (InkGeometry.isStrokeSelectedByLasso(stroke, lassoPathPoints, dx, dy)) {
                                    selectedStrokeIds.add(stroke.id)
                                }
                            }
                        }
                        lassoPathPoints.clear()
                        notifyLassoChanged()
                        invalidateInk()
                    }
                    LassoGestureMode.DRAG_SELECTION, LassoGestureMode.SCALE_SELECTION -> {
                        val afterById = layer.strokes
                            .filter { it.id in selectedStrokeIds }
                            .associateBy { it.id }
                        if (lassoSnapshotById.isNotEmpty() && lassoSnapshotById != afterById) {
                            undoManager.record(
                                InkAction.BatchUpdateStrokes(
                                    layerId = layer.id,
                                    beforeById = lassoSnapshotById,
                                    afterById = afterById
                                )
                            )
                            listener?.onDocumentModified()
                        }
                        lassoSnapshotById = emptyMap()
                        lassoOriginBoundsDoc = null
                        notifyLassoChanged()
                    }
                    LassoGestureMode.NONE -> Unit
                }
                lassoMode = LassoGestureMode.NONE
            }
        }
        return true
    }

    fun recolorSelectedStrokes(newColor: Int) {
        val layer = inkDocument?.activeLayer() ?: return
        if (selectedStrokeIds.isEmpty()) return
        val before = mutableMapOf<String, InkStroke>()
        val after = mutableMapOf<String, InkStroke>()
        for (i in layer.strokes.indices) {
            val s = layer.strokes[i]
            if (s.id in selectedStrokeIds) {
                before[s.id] = s
                val updated = InkGeometry.recolorStroke(s, newColor)
                layer.strokes[i] = updated
                after[s.id] = updated
            }
        }
        if (after.isNotEmpty()) {
            undoManager.record(InkAction.BatchUpdateStrokes(layer.id, before, after))
            listener?.onDocumentModified()
            invalidateInk()
        }
    }

    fun duplicateSelectedStrokes() {
        val layer = inkDocument?.activeLayer() ?: return
        if (selectedStrokeIds.isEmpty()) return
        val before = layer.strokes.toList()
        val newIds = LinkedHashSet<String>()
        val offset = 24f
        for (s in before) {
            if (s.id in selectedStrokeIds) {
                val dup = InkGeometry.translateStroke(s, offset, offset).copy(
                    id = "stk_${UUID.randomUUID().toString().take(10)}",
                    createdAt = System.currentTimeMillis()
                )
                layer.strokes.add(dup)
                newIds.add(dup.id)
            }
        }
        if (newIds.isNotEmpty()) {
            undoManager.record(InkAction.ReplaceStrokes(layer.id, before, layer.strokes.toList()))
            selectedStrokeIds.clear()
            selectedStrokeIds.addAll(newIds)
            notifyLassoChanged()
            listener?.onDocumentModified()
            invalidateInk()
        }
    }

    fun deleteSelectedStrokes() {
        val layer = inkDocument?.activeLayer() ?: return
        if (selectedStrokeIds.isEmpty()) return
        val removed = mutableListOf<Pair<Int, InkStroke>>()
        for (i in layer.strokes.indices) {
            val s = layer.strokes[i]
            if (s.id in selectedStrokeIds) {
                removed.add(i to s)
            }
        }
        if (removed.isNotEmpty()) {
            val action = InkAction.RemoveStrokes(layer.id, removed)
            action.apply(layer)
            undoManager.record(action)
            selectedStrokeIds.clear()
            notifyLassoChanged()
            listener?.onDocumentModified()
            invalidateInk()
        }
    }

    fun clearLassoSelection() {
        if (selectedStrokeIds.isNotEmpty()) {
            selectedStrokeIds.clear()
            notifyLassoChanged()
            invalidateInk()
        }
    }

    fun performUndo(): Boolean {
        val doc = inkDocument ?: return false
        val changed = undoManager.undo { id -> doc.layers.firstOrNull { it.id == id } }
        if (changed) {
            selectedStrokeIds.clear()
            notifyLassoChanged()
            listener?.onDocumentModified()
            invalidateInk()
        }
        return changed
    }

    fun performRedo(): Boolean {
        val doc = inkDocument ?: return false
        val changed = undoManager.redo { id -> doc.layers.firstOrNull { it.id == id } }
        if (changed) {
            selectedStrokeIds.clear()
            notifyLassoChanged()
            listener?.onDocumentModified()
            invalidateInk()
        }
        return changed
    }

    fun clearActiveLayer() {
        val layer = inkDocument?.activeLayer() ?: return
        if (layer.strokes.isEmpty()) return
        val before = layer.strokes.toList()
        layer.strokes.clear()
        undoManager.record(InkAction.ReplaceStrokes(layer.id, before, emptyList()))
        selectedStrokeIds.clear()
        notifyLassoChanged()
        listener?.onDocumentModified()
        invalidateInk()
    }

    private fun extractPoint(event: MotionEvent, historyIndex: Int): StrokePoint {
        val vx = if (historyIndex >= 0) event.getHistoricalX(historyIndex) else event.x
        val vy = if (historyIndex >= 0) event.getHistoricalY(historyIndex) else event.y
        val pressure = if (historyIndex >= 0) event.getHistoricalPressure(historyIndex) else event.pressure
        val orientation = if (historyIndex >= 0) event.getHistoricalOrientation(historyIndex) else event.orientation
        val tilt = if (historyIndex >= 0) {
            event.getHistoricalAxisValue(MotionEvent.AXIS_TILT, historyIndex)
        } else {
            event.getAxisValue(MotionEvent.AXIS_TILT)
        }
        val t = if (historyIndex >= 0) event.getHistoricalEventTime(historyIndex) else event.eventTime

        return StrokePoint(
            x = InkGeometry.toDocX(vx, webScale, effectiveScrollX),
            y = InkGeometry.toDocY(vy, webScale, webScrollY),
            pressure = pressure,
            tilt = tilt,
            orientation = orientation,
            t = t
        )
    }

    private fun resolveOffset(stroke: InkStroke): Triple<Float, Float, Boolean> {
        val anchor = stroke.anchor ?: return Triple(0f, 0f, true)
        val cur = measuredAnchors[anchor.selector] ?: return Triple(0f, 0f, true)
        if (!cur.visible) return Triple(0f, 0f, false)
        val (effLeft, effTop) = resolveEffectiveTopLeft(cur)
        return Triple(effLeft - anchor.initialRectLeft, effTop - anchor.initialRectTop, true)
    }

    private fun getSelectedBoundsDoc(layer: InkLayer): RectF? {
        if (selectedStrokeIds.isEmpty()) return null
        val selected = layer.strokes.filter { it.id in selectedStrokeIds }
        if (selected.isEmpty()) return null
        return InkGeometry.computeGroupBounds(selected) { s ->
            val (dx, dy, _) = resolveOffset(s)
            dx to dy
        }
    }

    private fun notifyLassoChanged() {
        val layer = inkDocument?.activeLayer()
        val boundsDoc = if (layer != null) getSelectedBoundsDoc(layer) else null
        if (boundsDoc == null) {
            listener?.onLassoSelectionChanged(false, null)
        } else {
            val viewRect = RectF(
                InkGeometry.toViewX(boundsDoc.left, webScale, effectiveScrollX),
                InkGeometry.toViewY(boundsDoc.top, webScale, webScrollY),
                InkGeometry.toViewX(boundsDoc.right, webScale, effectiveScrollX),
                InkGeometry.toViewY(boundsDoc.bottom, webScale, webScrollY)
            )
            listener?.onLassoSelectionChanged(true, viewRect)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val doc = inkDocument ?: return

        if (canvas.isHardwareAccelerated) {
            if (inkDirty || !settledInk.hasDisplayList() ||
                settledInk.width != width || settledInk.height != height
            ) {
                settledInk.setPosition(0, 0, width, height)
                val recording = settledInk.beginRecording()
                try {
                    drawSettledInk(recording, doc)
                } finally {
                    settledInk.endRecording()
                }
                inkDirty = false
            }
            canvas.drawRenderNode(settledInk)
        } else {
            drawSettledInk(canvas, doc)
        }
        if (!inkVisible) return

        // Visible DOM recognition frames + finger drag handles
        drawAnchorRecognitionFrames(canvas, doc)

        // Draw active in-progress stroke
        if (isDrawingStroke && activePoints.isNotEmpty()) {
            val tool = brushSettings.activeTool
            val previewStroke = InkStroke(
                id = "preview",
                tool = tool,
                color = when (tool) {
                    ToolType.HIGHLIGHTER -> brushSettings.highlighterColor
                    ToolType.SHAPE -> brushSettings.shapeColor
                    else -> brushSettings.penColor
                },
                width = when (tool) {
                    ToolType.HIGHLIGHTER -> brushSettings.highlighterWidth
                    ToolType.SHAPE -> brushSettings.shapeWidth
                    else -> brushSettings.penWidth
                },
                alpha = if (tool == ToolType.HIGHLIGHTER) 0.36f else 1f,
                pressureEnabled = brushSettings.pressureEnabled && tool == ToolType.FOUNTAIN_PEN,
                shapeType = if (tool == ToolType.SHAPE) brushSettings.shapeType else null,
                points = activePoints
            )
            drawStroke(canvas, previewStroke, webScale, effectiveScrollX, webScrollY, 0f, 0f)
        }

        // Draw lasso loop
        if (lassoMode == LassoGestureMode.DRAW_LOOP && lassoPathPoints.size >= 2) {
            val loopPath = InkGeometry.buildSmoothPath(
                lassoPathPoints, webScale, effectiveScrollX, webScrollY
            )
            canvas.drawPath(loopPath, lassoLoopPaint)
        }

        // Draw lasso selection box + scale handle
        val activeLayer = doc.activeLayer()
        val selectedBoundsDoc = getSelectedBoundsDoc(activeLayer)
        if (selectedBoundsDoc != null) {
            val vx1 = InkGeometry.toViewX(selectedBoundsDoc.left, webScale, effectiveScrollX)
            val vy1 = InkGeometry.toViewY(selectedBoundsDoc.top, webScale, webScrollY)
            val vx2 = InkGeometry.toViewX(selectedBoundsDoc.right, webScale, effectiveScrollX)
            val vy2 = InkGeometry.toViewY(selectedBoundsDoc.bottom, webScale, webScrollY)
            canvas.drawRect(vx1, vy1, vx2, vy2, selectionBoxPaint)
            canvas.drawCircle(vx2, vy2, 12f, selectionHandlePaint)
            canvas.drawCircle(vx2, vy2, 12f, selectionHandleStrokePaint)
        }

        // Draw eraser indicator ring
        if (eraserCursorActive) {
            canvas.drawCircle(eraserCursorViewX, eraserCursorViewY, brushSettings.eraserRadius, eraserCursorPaint)
        } else if (hoverActive) {
            val r = if (brushSettings.activeTool == ToolType.ERASER) {
                brushSettings.eraserRadius
            } else {
                max(6f, (brushSettings.penWidth * webScale) * 0.6f)
            }
            canvas.drawCircle(hoverViewX, hoverViewY, r, hoverPaint)
        }
    }

    private fun drawSettledInk(canvas: Canvas, doc: InkDocument) {
        // 1. Extended left/right margin paper canvas beyond the webpage
        drawExtendedMarginCanvas(canvas)

        if (!inkVisible) return

        val viewLeftDoc = InkGeometry.toDocX(0f, webScale, effectiveScrollX) - 32f
        val viewTopDoc = InkGeometry.toDocY(0f, webScale, webScrollY) - 32f
        val viewRightDoc = InkGeometry.toDocX(width.toFloat(), webScale, effectiveScrollX) + 32f
        val viewBottomDoc = InkGeometry.toDocY(height.toFloat(), webScale, webScrollY) + 32f

        val activeOverlays = measuredAnchors.values.filter {
            it.visible && it.isOverlay && it.width > 1f && it.height > 1f
        }
        val overlaySelectorSet = activeOverlays
            .flatMap { listOf(it.selector, it.selector.substringBefore("@@")) }
            .toSet()

        val expandedList = orderedVisibleExpandedSelectors(doc)
        val expandedSet = expandedList.toSet()

        val popupClipPath = Path()
        if (activeOverlays.isNotEmpty()) {
            val radius = dpF(12f)
            for (ov in activeOverlays) {
                val exp = doc.anchorExpansions[ov.selector] ?: AnchorExpansion()
                val ovRect = computeExpandedViewRect(ov, exp)
                popupClipPath.addRoundRect(ovRect, radius, radius, Path.Direction.CW)
            }
        }

        // 2 & 3. Background Webpage Strokes + Expanded Cards (clipped out behind open popups)
        val bgSave = canvas.save()
        if (!popupClipPath.isEmpty) {
            canvas.clipOutPath(popupClipPath)
        }

        // Pass 1: Draw base webpage strokes not yet rendered natively inside DOM (e.g. margin strokes, transient active strokes, lasso selection)
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (stroke in layer.strokes) {
                if (stroke.id in domRenderedStrokeIds && stroke.id !in nativeStrokeIds) continue
                if (stroke.id in pendingAnchorStrokeIds) continue
                val sel = stroke.anchor?.selector
                if (sel in expandedSet || sel in overlaySelectorSet) continue
                drawStrokeIfVisibleInView(canvas, stroke, viewLeftDoc, viewTopDoc, viewRightDoc, viewBottomDoc)
            }
        }

        // Pass 2: Background expanded cards (excluding open popups)
        for (selector in expandedList) {
            if (selector in overlaySelectorSet) continue
            if (selector !in domRenderedPaperSelectors) {
                drawSingleExpandedOverflowPaper(canvas, doc, selector)
            }
            for (layer in doc.layers) {
                if (!layer.visible) continue
                for (stroke in layer.strokes) {
                    if (stroke.id in domRenderedStrokeIds && stroke.id !in nativeStrokeIds) continue
                    if (stroke.anchor?.selector != selector) continue
                    drawStrokeIfVisibleInView(canvas, stroke, viewLeftDoc, viewTopDoc, viewRightDoc, viewBottomDoc)
                }
            }
        }
        canvas.restoreToCount(bgSave)

        // Pass 3: Open Popups Layer (drawn cleanly on top of page background)
        for (ov in activeOverlays) {
            val exp = doc.anchorExpansions[ov.selector]
            if (exp != null && (exp.extraWidth > 2f || exp.extraHeight > 2f) && ov.selector !in domRenderedPaperSelectors) {
                drawSingleExpandedOverflowPaper(canvas, doc, ov.selector)
            }
            val rawSel = ov.selector.substringBefore("@@")
            for (layer in doc.layers) {
                if (!layer.visible) continue
                for (stroke in layer.strokes) {
                    if (stroke.id in domRenderedStrokeIds && stroke.id !in nativeStrokeIds) continue
                    val sSel = stroke.anchor?.selector ?: continue
                    if (sSel != ov.selector && sSel != rawSel) continue
                    drawStrokeIfVisibleInView(canvas, stroke, viewLeftDoc, viewTopDoc, viewRightDoc, viewBottomDoc)
                }
            }
        }

        // Until hit testing returns, preserve the same stacking as the live pen.
        // Otherwise the popup clip hides the stroke for one frame on pen-up.
        if (pendingAnchorStrokeIds.isNotEmpty()) {
            for (layer in doc.layers) {
                if (!layer.visible) continue
                for (stroke in layer.strokes) {
                    if (stroke.id in pendingAnchorStrokeIds) {
                        drawStrokeIfVisibleInView(canvas, stroke, viewLeftDoc, viewTopDoc, viewRightDoc, viewBottomDoc)
                    }
                }
            }
        }
    }

    private fun drawExtendedMarginCanvas(canvas: Canvas) {
        val pw = if (paperWidthPx > 1f) paperWidthPx else width.toFloat()
        val paperLeft = paperLeftPx - extraPanX
        val paperRight = paperLeft + pw
        if (paperLeft > 0.5f) {
            val leftEnd = paperLeft.coerceIn(0f, width.toFloat())
            val rect = RectF(0f, 0f, leftEnd, height.toFloat())
            canvas.drawRect(rect, marginBgPaint)
            drawDotGrid(canvas, rect)
            canvas.drawLine(leftEnd, 0f, leftEnd, height.toFloat(), marginDividerPaint)
        }
        if (paperRight < width - 0.5f) {
            val rightStart = paperRight.coerceIn(0f, width.toFloat())
            val rect = RectF(rightStart, 0f, width.toFloat(), height.toFloat())
            canvas.drawRect(rect, marginBgPaint)
            drawDotGrid(canvas, rect)
            canvas.drawLine(rightStart, 0f, rightStart, height.toFloat(), marginDividerPaint)
        }
    }

    private fun drawStrokeIfVisibleInView(
        canvas: Canvas,
        stroke: InkStroke,
        viewLeftDoc: Float,
        viewTopDoc: Float,
        viewRightDoc: Float,
        viewBottomDoc: Float
    ) {
        val (dx, dy, visible) = resolveOffset(stroke)
        if (!visible) return
        val bounds = InkGeometry.computeBounds(stroke, dx, dy)
        if (bounds.right < viewLeftDoc || bounds.left > viewRightDoc ||
            bounds.bottom < viewTopDoc || bounds.top > viewBottomDoc
        ) {
            return
        }
        drawStroke(canvas, stroke, webScale, effectiveScrollX, webScrollY, dx, dy)
    }

    private fun drawSingleExpandedOverflowPaper(canvas: Canvas, doc: InkDocument, selector: String) {
        val exp = doc.anchorExpansions[selector] ?: return
        val rect = measuredAnchors[selector] ?: return
        if (!rect.visible || rect.width <= 1f) return
        val needsPaper = if (rect.isOverlay) (exp.extraWidth > 2f || exp.extraHeight > 2f) else (exp.extraWidth > 2f)
        if (!needsPaper) return
        val radius = dpF(12f)
        val orig = computeOrigViewRect(rect, exp)
        val full = computeExpandedViewRect(rect, exp)

        val saveCount = canvas.save()
        canvas.clipOutRect(orig)
        canvas.drawRoundRect(full, radius, radius, overflowPaperPaint)
        canvas.clipRect(full)
        drawDotGrid(canvas, full)
        canvas.drawRoundRect(full, radius, radius, overflowPaperBorderPaint)
        canvas.restoreToCount(saveCount)
    }

    private fun drawAnchorRecognitionFrames(canvas: Canvas, doc: InkDocument) {
        if (!showAnchorFrames || !frameChromeVisible || frameChromeAlpha <= 0.01f) return
        val selectors = collectDisplayableFrameSelectors(doc)
        if (selectors.isEmpty()) return
        val alphaInt = (frameChromeAlpha * 255f).toInt().coerceIn(0, 255)
        val layerSave = if (alphaInt < 252) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alphaInt) else -1
        val radius = dpF(12f)
        val halfHandleW = dpF(18f)
        val cornerArcR = dpF(12f)

        for (selector in selectors) {
            val rect = measuredAnchors[selector] ?: continue
            if (!rect.visible || rect.width <= 1f) continue
            val exp = doc.anchorExpansions[selector] ?: AnchorExpansion()
            val full = computeExpandedViewRect(rect, exp)
            val isExpanded = exp.extraWidth > 2f || exp.extraHeight > 2f

            // Dashed border box
            canvas.drawRoundRect(full, radius, radius, anchorFrameBorderPaint)

            // Slim solid line handle centered on bottom dashed edge
            val cx = (full.left + full.right) * 0.5f
            canvas.drawLine(cx - halfHandleW, full.bottom, cx + halfHandleW, full.bottom, anchorBottomHandlePaint)

            // Bottom-right minimalist rounded corner arc grip
            val arcRect = RectF(
                full.right - cornerArcR * 2f,
                full.bottom - cornerArcR * 2f,
                full.right,
                full.bottom
            )
            canvas.drawArc(arcRect, 0f, 90f, false, anchorCornerArcPaint)

            // Top-right reset chip when expanded
            if (isExpanded) {
                val chipRect = computeResetChipRect(full)
                canvas.drawRoundRect(chipRect, dpF(11f), dpF(11f), anchorResetChipPaint)
                canvas.drawRoundRect(chipRect, dpF(11f), dpF(11f), anchorFrameBorderPaint)
                anchorResetTextPaint.textSize = dpF(10.5f)
                val fm = anchorResetTextPaint.fontMetrics
                val textY = chipRect.centerY() - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText("恢复", chipRect.centerX(), textY, anchorResetTextPaint)
            }
        }
        if (layerSave >= 0) {
            canvas.restoreToCount(layerSave)
        }
    }

    private fun drawDotGrid(canvas: Canvas, region: RectF) {
        val step = (24f * webScale).coerceAtLeast(dpF(14f))
        val originX = -effectiveScrollX
        val originY = -webScrollY
        val startCol = kotlin.math.floor(((region.left - originX) / step).toDouble()).toInt()
        val endCol = kotlin.math.ceil(((region.right - originX) / step).toDouble()).toInt()
        val startRow = kotlin.math.floor(((region.top - originY) / step).toDouble()).toInt()
        val endRow = kotlin.math.ceil(((region.bottom - originY) / step).toDouble()).toInt()
        val dotR = dpF(1.2f)
        for (r in startRow..endRow) {
            val y = originY + r * step
            if (y < region.top + 4f || y > region.bottom - 4f) continue
            for (c in startCol..endCol) {
                val x = originX + c * step
                if (x < region.left + 4f || x > region.right - 4f) continue
                canvas.drawCircle(x, y, dotR, dotGridPaint)
            }
        }
    }

    fun computeVisibleStrokeViewXRange(scale: Float, baseWidth: Int): Pair<Float, Float> {
        var minX = 0f
        var maxX = baseWidth.toFloat()
        val doc = inkDocument ?: return minX to maxX
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (stroke in layer.strokes) {
                val (dx, _, visible) = resolveOffset(stroke)
                if (!visible) continue
                val b = InkGeometry.computeRawBounds(stroke, dx, 0f)
                if (b.isEmpty) continue
                val vx1 = b.left * scale
                val vx2 = b.right * scale
                if (vx1 < minX) minX = vx1
                if (vx2 > maxX) maxX = vx2
            }
        }
        for ((selector, exp) in doc.anchorExpansions) {
            if (exp.extraWidth <= 2f && exp.extraHeight <= 2f) continue
            val rect = measuredAnchors[selector] ?: continue
            if (!rect.visible) continue
            val rightX = (rect.left + rect.width + exp.extraWidth) * scale + 16f
            if (rightX > maxX) maxX = rightX
        }
        return minX to maxX
    }

    fun drawAllVisibleStrokesToCanvas(
        canvas: Canvas,
        scale: Float,
        scrollX: Float,
        scrollY: Float
    ) {
        val doc = inkDocument ?: return
        val radius = dpF(12f)
        val expandedList = orderedVisibleExpandedSelectors(doc)
        val expandedSet = expandedList.toSet()

        // Pass 1: base strokes
        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (stroke in layer.strokes) {
                if (stroke.anchor?.selector in expandedSet) continue
                val (dx, dy, visible) = resolveOffset(stroke)
                if (!visible) continue
                drawStroke(canvas, stroke, scale, scrollX, scrollY, dx, dy)
            }
        }

        // Pass 2: each horizontally-expanded card's right-side opaque paper followed by its own strokes
        for (selector in expandedList) {
            val exp = doc.anchorExpansions[selector] ?: continue
            val rect = measuredAnchors[selector] ?: continue
            val (effLeft, effTop) = resolveEffectiveTopLeft(rect)
            val baseH = if (rect.baseHeight > 1f) rect.baseHeight else rect.height
            val fullH = max(rect.height, baseH + exp.extraHeight)
            val orig = RectF(
                InkGeometry.toViewX(effLeft, scale, scrollX),
                InkGeometry.toViewY(effTop, scale, scrollY),
                InkGeometry.toViewX(effLeft + rect.width, scale, scrollX),
                InkGeometry.toViewY(effTop + fullH, scale, scrollY)
            )
            val full = RectF(
                orig.left,
                orig.top,
                InkGeometry.toViewX(effLeft + rect.width + exp.extraWidth, scale, scrollX),
                orig.bottom
            )
            val saveCount = canvas.save()
            canvas.clipOutRect(orig)
            canvas.drawRoundRect(full, radius, radius, overflowPaperPaint)
            canvas.drawRoundRect(full, radius, radius, overflowPaperBorderPaint)
            canvas.restoreToCount(saveCount)

            for (layer in doc.layers) {
                if (!layer.visible) continue
                for (stroke in layer.strokes) {
                    if (stroke.anchor?.selector != selector) continue
                    val (dx, dy, visible) = resolveOffset(stroke)
                    if (!visible) continue
                    drawStroke(canvas, stroke, scale, scrollX, scrollY, dx, dy)
                }
            }
        }
    }

    private fun drawStroke(
        canvas: Canvas,
        stroke: InkStroke,
        scale: Float,
        scrollX: Float,
        scrollY: Float,
        dx: Float,
        dy: Float
    ) {
        when (stroke.tool) {
            ToolType.FOUNTAIN_PEN -> {
                if (stroke.pressureEnabled) {
                    fillPaint.color = stroke.color
                    fillPaint.alpha = (stroke.alpha * 255).toInt().coerceIn(0, 255)
                    val ribbon = InkGeometry.buildCalligraphyOutlinePath(
                        stroke.points, stroke.width, true, scale, scrollX, scrollY, dx, dy
                    )
                    canvas.drawPath(ribbon, fillPaint)
                } else {
                    strokePaint.style = Paint.Style.STROKE
                    strokePaint.color = stroke.color
                    strokePaint.alpha = (stroke.alpha * 255).toInt().coerceIn(0, 255)
                    strokePaint.strokeWidth = (stroke.width * scale).coerceAtLeast(1f)
                    val path = InkGeometry.buildSmoothPath(stroke.points, scale, scrollX, scrollY, dx, dy)
                    canvas.drawPath(path, strokePaint)
                }
            }
            ToolType.BALLPOINT -> {
                strokePaint.style = Paint.Style.STROKE
                strokePaint.color = stroke.color
                strokePaint.alpha = (stroke.alpha * 255).toInt().coerceIn(0, 255)
                strokePaint.strokeWidth = (stroke.width * scale).coerceAtLeast(1f)
                val path = InkGeometry.buildSmoothPath(stroke.points, scale, scrollX, scrollY, dx, dy)
                canvas.drawPath(path, strokePaint)
            }
            ToolType.HIGHLIGHTER -> {
                val paint = if (highlighterMaskMode) {
                    highlighterMaskPaint.color = stroke.color or (0xFF shl 24)
                    highlighterMaskPaint.alpha = 255
                    highlighterMaskPaint.strokeWidth = (stroke.width * scale).coerceAtLeast(4f)
                    highlighterMaskPaint
                } else {
                    highlighterPaint.color = stroke.color
                    highlighterPaint.alpha = (stroke.alpha * 255).toInt().coerceIn(20, 140)
                    highlighterPaint.strokeWidth = (stroke.width * scale).coerceAtLeast(4f)
                    highlighterPaint
                }
                val hlPts = if (stroke.points.size > 2) {
                    InkGeometry.simplifyHighlighterPoints(stroke.points, stroke.width)
                } else {
                    stroke.points
                }
                val path = InkGeometry.buildSmoothPath(hlPts, scale, scrollX, scrollY, dx, dy)
                canvas.drawPath(path, paint)
            }
            ToolType.SHAPE -> {
                val shapeType = stroke.shapeType ?: ShapeType.LINE
                val path = InkGeometry.buildShapePath(shapeType, stroke.points, scale, scrollX, scrollY, dx, dy)
                if (shapeType == ShapeType.DASHED_LINE) {
                    dashedPaint.color = stroke.color
                    dashedPaint.alpha = (stroke.alpha * 255).toInt().coerceIn(0, 255)
                    dashedPaint.strokeWidth = (stroke.width * scale).coerceAtLeast(1f)
                    val dash = (12f * scale).coerceAtLeast(6f)
                    val gap = (8f * scale).coerceAtLeast(4f)
                    dashedPaint.pathEffect = DashPathEffect(floatArrayOf(dash, gap), 0f)
                    canvas.drawPath(path, dashedPaint)
                } else {
                    strokePaint.style = Paint.Style.STROKE
                    strokePaint.color = stroke.color
                    strokePaint.alpha = (stroke.alpha * 255).toInt().coerceIn(0, 255)
                    strokePaint.strokeWidth = (stroke.width * scale).coerceAtLeast(1f)
                    canvas.drawPath(path, strokePaint)
                }
            }
            ToolType.ERASER, ToolType.LASSO -> Unit
        }
    }

    companion object {
        private const val CLUSTER_TIME_WINDOW_MS = 3500L
        private const val CLUSTER_DISTANCE_CSS_PX = 24f
        private const val FRAME_CHROME_TIMEOUT_MS = 4000L
        private const val DEFAULT_BLUE_FRAME_STREAK_THRESHOLD = 8
        private const val BLUE_FRAME_STREAK_WINDOW_MS = 12_000L
    }
}
