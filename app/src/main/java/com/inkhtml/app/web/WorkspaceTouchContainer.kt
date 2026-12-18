package com.inkhtml.app.web

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.OverScroller
import com.inkhtml.app.ink.InkOverlayView
import com.inkhtml.app.ink.StylusButtonHandler
import com.inkhtml.app.model.InteractionMode
import com.inkhtml.app.model.PalmSensitivity
import com.inkhtml.app.model.StylusConfig
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class WorkspaceTouchContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    lateinit var webView: InkWebView
        private set
    lateinit var inkOverlay: InkOverlayView
        private set

    var interactionMode: InteractionMode = InteractionMode.ANNOTATE
    var stylusConfig: StylusConfig = StylusConfig()
        set(value) {
            field = value
            inkOverlay.penConfig = value
            inkOverlay.autoDomAnchor = value.autoDomAnchor
            inkOverlay.showHoverCursor = value.showHoverCursor
            inkOverlay.showAnchorFrames = value.showAnchorFrames
            inkOverlay.anchorFrameRevealStrokeCount = value.anchorFrameRevealStrokeCount
        }

    var stylusButtonHandler: StylusButtonHandler? = null
    var onExtraPanChanged: ((Float) -> Unit)? = null
    var onSettledZoomCommitted: (
        (
            targetWebViewWidthPx: Int,
            targetCanvasZoom: Float,
            anchorDocCssX: Float?,
            anchorDocCssY: Float?,
            anchorFocusX: Float,
            anchorFocusY: Float
        ) -> Unit
    )? = null

    var extraPanX: Float = 0f
        private set

    var canvasZoom: Float = 1.0f
        private set

    private var settledZoom: Float = 1.0f
    private val minCanvasZoom: Float = 0.25f
    private val maxCanvasZoom: Float = 3.5f

    private val viewConfig = ViewConfiguration.get(context)
    private val touchSlop = viewConfig.scaledTouchSlop.toFloat()
    private val minFlingVelocity = viewConfig.scaledMinimumFlingVelocity.toFloat()
    private val maxFlingVelocity = viewConfig.scaledMaximumFlingVelocity.toFloat()

    // Crisp damped scroller (higher friction than default Android/Chromium ice-like fling)
    private val canvasScroller = OverScroller(context).apply {
        setFriction(ViewConfiguration.getScrollFriction() * 2.4f)
    }
    private var velocityTracker: VelocityTracker? = null
    private var downWebScrollY: Int = 0
    private var downCanvasX = 0f
    private var pinchCanvasX = 0f
    private var pinchScrollY = 0

    private val maxLeftMarginCss: Float = 560f
    private val maxRightMarginCss: Float = 840f

    private fun maxLeftPanPx(): Float =
        maxLeftMarginCss * webView.currentScale.coerceAtLeast(0.5f) + (width - webView.width).coerceAtLeast(0) * 0.5f

    private fun maxRightPanPx(): Float =
        maxRightMarginCss * webView.currentScale.coerceAtLeast(0.5f) + (width - webView.width).coerceAtLeast(0) * 0.5f

    private var isStylusDrawing = false
    private var isStylusHovering = false
    private var lastStylusEventTime = 0L
    private var webViewHasActiveGesture = false
    private var palmRejectedFingerActive = false

    private enum class FingerGestureMode {
        UNDECIDED,
        MARGIN_PAN,
        MARGIN_VERTICAL_SCROLL,
        WEBVIEW
    }

    private var fingerMode = FingerGestureMode.UNDECIDED
    private var fingerDownX = 0f
    private var fingerDownY = 0f
    private var fingerLastY = 0f
    private var startedInMargin = false
    private var anchorResizeActive = false

    // Unified pinch-zoom state (0.25x .. 3.5x)
    private var isPinching = false
    private var pinchGestureActive = false
    private var hasPinchAnchor = false
    private var pinchAnchorDocCssX: Float = 0f
    private var pinchAnchorDocCssY: Float = 0f
    private var pinchStartFocusX: Float = 0f
    private var pinchStartFocusY: Float = 0f
    private var pinchLastFocusX: Float = 0f
    private var pinchLastFocusY: Float = 0f
    private var lastViewportScale: Float = 1f
    private var adjustingScrollForMargin = false

    // Zero-flicker freeze snapshot held only during Chromium viewport snap (~80ms)
    private var freezeBitmap: Bitmap? = null
    val awaitingZoomFrame: Boolean get() = freezeBitmap != null
    private val nextGesture = ArrayDeque<MotionEvent>()
    private var isCapturingFreeze = false
    private val freezeDstRect = Rect()
    private val clearFreezeTimeoutRunnable = Runnable { clearFreezeSnapshot() }

    private fun lockPinchAnchor(focusX: Float, focusY: Float) {
        if (!::webView.isInitialized) return
        if (!canvasScroller.isFinished) canvasScroller.abortAnimation()
        webView.scrollTo(webView.scrollX, webView.scrollY)
        val liveScale = webView.readLiveScale().coerceAtLeast(0.1f)
        val paperLeftOnScreen = webView.left.toFloat() - extraPanX
        pinchCanvasX = webView.scrollX + extraPanX
        pinchScrollY = webView.scrollY
        pinchAnchorDocCssX = (webView.scrollX.toFloat() + focusX - paperLeftOnScreen) / liveScale
        pinchAnchorDocCssY = (webView.scrollY.toFloat() + focusY) / liveScale
        pinchStartFocusX = focusX
        pinchStartFocusY = focusY
        pinchLastFocusX = focusX
        pinchLastFocusY = focusY
        hasPinchAnchor = true
    }

    private val unifiedScaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                if (::webView.isInitialized && !hasPinchAnchor) {
                    clearFreezeSnapshot()
                    lockPinchAnchor(detector.focusX, detector.focusY)
                }
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                if (!factor.isFinite() || factor <= 0f) return false
                if (!hasPinchAnchor) lockPinchAnchor(detector.focusX, detector.focusY)
                pinchGestureActive = true
                val nextZ = (canvasZoom * factor).coerceIn(minCanvasZoom, maxCanvasZoom)
                applyPinchPreview(nextZ, detector.focusX, detector.focusY)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                commitPendingZoomIfNeeded()
            }
        }
    ).apply { isQuickScaleEnabled = false }

    private fun applyPinchPreview(scale: Float, focusX: Float, focusY: Float) {
        val clamped = scale.coerceIn(minCanvasZoom, maxCanvasZoom)
        canvasZoom = if (abs(clamped - 1.0f) < 0.008f) 1.0f else clamped
        pinchLastFocusX = focusX
        val horizontalPan = abs(canvasZoom - settledZoom) < 0.018f * settledZoom.coerceAtLeast(0.5f) &&
            CanvasPan.horizontal(focusX - pinchStartFocusX, focusY - pinchStartFocusY)
        pinchLastFocusY = if (horizontalPan) pinchStartFocusY else focusY

        if (::webView.isInitialized && ::inkOverlay.isInitialized && width > 0) {
            val ratio = (canvasZoom / settledZoom.coerceAtLeast(minCanvasZoom)).coerceIn(0.15f, 6.0f)
            val dx = focusX - pinchStartFocusX
            val dy = pinchLastFocusY - pinchStartFocusY

            val paperLeftOnScreen = webView.left.toFloat() - extraPanX
            webView.pivotX = pinchStartFocusX - paperLeftOnScreen
            webView.pivotY = pinchStartFocusY
            webView.scaleX = ratio
            webView.scaleY = ratio
            webView.translationX = -extraPanX + dx
            webView.translationY = dy

            inkOverlay.pivotX = pinchStartFocusX
            inkOverlay.pivotY = pinchStartFocusY
            inkOverlay.scaleX = ratio
            inkOverlay.scaleY = ratio
            inkOverlay.translationX = dx
            inkOverlay.translationY = dy
        }
        invalidate()
    }

    private fun captureFreezeSnapshot() {
        clearFreezeSnapshot()
        if (width <= 0 || height <= 0) return
        val sw = (width / 2).coerceAtLeast(1)
        val sh = (height / 2).coerceAtLeast(1)
        val bmp = runCatching { Bitmap.createBitmap(sw, sh, Bitmap.Config.RGB_565) }.getOrNull() ?: return
        val c = Canvas(bmp)
        c.scale(0.5f, 0.5f)
        isCapturingFreeze = true
        try {
            draw(c)
        } finally {
            isCapturingFreeze = false
        }
        freezeBitmap = bmp
        removeCallbacks(clearFreezeTimeoutRunnable)
        postDelayed(clearFreezeTimeoutRunnable, 260L)
        invalidate()
    }

    fun clearFreezeSnapshot() {
        removeCallbacks(clearFreezeTimeoutRunnable)
        val old = freezeBitmap
        freezeBitmap = null
        if (old != null) {
            if (!old.isRecycled) old.recycle()
            invalidate()
            // Finish the previous layout before sampling the next gesture's anchor.
            // A replayed gesture may itself commit another zoom.
            while (nextGesture.isNotEmpty() && !awaitingZoomFrame) {
                val event = nextGesture.removeFirst()
                try {
                    if (isAttachedToWindow) handleWorkspaceEvent(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }

    private fun resetPreviewTransforms() {
        if (!::webView.isInitialized || !::inkOverlay.isInitialized) return
        webView.scaleX = 1f
        webView.scaleY = 1f
        webView.translationX = -extraPanX
        webView.translationY = 0f
        inkOverlay.scaleX = 1f
        inkOverlay.scaleY = 1f
        inkOverlay.translationX = 0f
        inkOverlay.translationY = 0f
    }

    private fun commitPendingZoomIfNeeded() {
        val hadGesture = pinchGestureActive
        pinchGestureActive = false
        val anchorCssX = if (hasPinchAnchor) pinchAnchorDocCssX else null
        val anchorCssY = if (hasPinchAnchor) pinchAnchorDocCssY else null
        val focusX = pinchLastFocusX
        val focusY = pinchLastFocusY
        hasPinchAnchor = false

        if (!hadGesture) return

        val prevSettled = settledZoom
        val targetZ = canvasZoom

        // Ignore small changes in span, but commit the translation shown in preview.
        if (abs(targetZ - prevSettled) < 0.018f * prevSettled.coerceAtLeast(0.5f)) {
            canvasZoom = prevSettled
            resetPreviewTransforms()
            val dx = focusX - pinchStartFocusX
            val dy = focusY - pinchStartFocusY
            if (hypot(dx, dy) > touchSlop) {
                val y = if (CanvasPan.horizontal(dx, dy)) pinchScrollY
                    else (pinchScrollY - dy).roundToInt().coerceIn(0, maxVerticalScrollPx())
                panTo(pinchCanvasX - dx, y)
            }
            invalidate()
            return
        }

        // Freeze current visual frame while Chromium silently updates width, scale, and scroll
        captureFreezeSnapshot()

        // The final margin is derived from the focal point after layout. Scaling
        // the old margin here would count the translation a second time.
        val newWebW = applySettledLayout(targetZ)
        if (newWebW > 0) {
            onSettledZoomCommitted?.invoke(newWebW, targetZ, anchorCssX, anchorCssY, focusX, focusY)
        } else {
            clearFreezeSnapshot()
        }
    }

    private fun applySettledLayout(scale: Float): Int {
        val clamped = scale.coerceIn(minCanvasZoom, maxCanvasZoom)
        val normalized = if (abs(clamped - 1.0f) < 0.008f) 1.0f else clamped
        settledZoom = normalized
        canvasZoom = normalized

        if (!::webView.isInitialized || !::inkOverlay.isInitialized) return 0

        resetPreviewTransforms()

        val containerW = width
        if (containerW <= 0) return 0

        val targetLpW = if (normalized >= 0.999f) {
            LayoutParams.MATCH_PARENT
        } else {
            (containerW * normalized).roundToInt().coerceAtLeast((containerW * minCanvasZoom).roundToInt())
        }
        val effectiveW = if (normalized >= 0.999f) containerW else targetLpW

        // WebView width reflects zoomed-out paper size (height ALWAYS MATCH_PARENT -> zero hardware white clip!)
        val wLp = (webView.layoutParams as? LayoutParams)
            ?: LayoutParams(targetLpW, LayoutParams.MATCH_PARENT)
        if (wLp.width != targetLpW ||
            wLp.height != LayoutParams.MATCH_PARENT ||
            wLp.gravity != (Gravity.CENTER_HORIZONTAL or Gravity.TOP)
        ) {
            wLp.width = targetLpW
            wLp.height = LayoutParams.MATCH_PARENT
            wLp.gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            webView.layoutParams = wLp
        }

        // InkOverlay ALWAYS stays MATCH_PARENT x MATCH_PARENT across the entire giant canvas!
        val oLp = (inkOverlay.layoutParams as? LayoutParams)
            ?: LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        if (oLp.width != LayoutParams.MATCH_PARENT || oLp.height != LayoutParams.MATCH_PARENT) {
            oLp.width = LayoutParams.MATCH_PARENT
            oLp.height = LayoutParams.MATCH_PARENT
            oLp.gravity = Gravity.TOP or Gravity.START
            inkOverlay.layoutParams = oLp
        }

        setBackgroundColor(Color.parseColor("#EEF2F6"))
        val paperLeft = (containerW - effectiveW) * 0.5f
        inkOverlay.syncViewport(webView.scrollX, webView.scrollY, webView.currentScale, extraPanX, paperLeft, effectiveW.toFloat())
        invalidate()
        return effectiveW
    }

    fun setCanvasZoomOut(scale: Float): Int {
        pinchGestureActive = false
        hasPinchAnchor = false
        clearFreezeSnapshot()
        return applySettledLayout(scale)
    }

    fun resetCanvasZoomOut(): Int {
        pinchGestureActive = false
        hasPinchAnchor = false
        clearFreezeSnapshot()
        return applySettledLayout(1.0f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (::webView.isInitialized && ::inkOverlay.isInitialized) {
            applySettledLayout(settledZoom)
        }
    }

    fun attachChildren(web: InkWebView, overlay: InkOverlayView) {
        webView = web
        inkOverlay = overlay
        setBackgroundColor(Color.parseColor("#EEF2F6"))
        lastViewportScale = webView.currentScale
        syncInkOverlayViewport(webView.scrollX, webView.scrollY, webView.currentScale)
        webView.onViewportChangedListener = { sx, sy, scale ->
            if (!adjustingScrollForMargin) {
                reconcileMarginOnViewportChange(sx, sy, scale)
                syncInkOverlayViewport(webView.scrollX, webView.scrollY, scale)
            }
        }
    }

    private fun currentPaperLeft(): Float = if (::webView.isInitialized) webView.left.toFloat() else 0f
    private fun currentPaperWidth(): Float = if (::webView.isInitialized && webView.width > 0) webView.width.toFloat() else width.toFloat()

    private fun syncInkOverlayViewport(sx: Int, sy: Int, scale: Float) {
        inkOverlay.syncViewport(sx, sy, scale, extraPanX, currentPaperLeft(), currentPaperWidth())
    }

    fun restoreZoomFocus(docX: Float, docY: Float, focusX: Float, focusY: Float, scale: Float) {
        val x = CanvasPan.focusOffset(docX, scale, focusX, currentPaperLeft())
        val y = CanvasPan.focusOffset(docY, scale, focusY, 0f).roundToInt()
        panTo(x, y.coerceIn(0, maxVerticalScrollPx()))
    }

    private fun panTo(x: Float, y: Int) {
        val pan = CanvasPan.resolve(x, webView.maxHorizontalScrollPx(), maxLeftPanPx(), maxRightPanPx())
        val changed = extraPanX != pan.margin
        adjustingScrollForMargin = true
        try {
            extraPanX = pan.margin
            webView.translationX = -extraPanX
            webView.scrollTo(pan.scrollX, y)
        } finally {
            adjustingScrollForMargin = false
        }
        syncInkOverlayViewport(webView.scrollX, webView.scrollY, webView.currentScale)
        if (changed) onExtraPanChanged?.invoke(extraPanX)
    }

    private fun reconcileMarginOnViewportChange(sx: Int, sy: Int, scale: Float) {
        val prevScale = lastViewportScale
        val scaleChanged = prevScale > 0.1f && abs(scale - prevScale) > 0.0005f
        if (scaleChanged) {
            lastViewportScale = scale
            return
        }

        // Scroll changed at constant zoom while margin is open: absorb back smoothly only when page can pan horizontally
        if (extraPanX < -0.5f && sx > 2) {
            val absorbed = extraPanX + sx
            if (absorbed < -0.5f) {
                extraPanX = absorbed.coerceIn(-maxLeftPanPx(), 0f)
                webView.translationX = -extraPanX
                pinWebViewToMarginEdge(sx, sy)
                onExtraPanChanged?.invoke(extraPanX)
            } else {
                resetExtraPan()
            }
        } else if (extraPanX > 0.5f) {
            val maxSx = webView.maxHorizontalScrollPx()
            val deltaFromRightEdge = maxSx - sx
            if (deltaFromRightEdge > 2) {
                val absorbed = extraPanX - deltaFromRightEdge
                if (absorbed > 0.5f) {
                    extraPanX = absorbed.coerceIn(0f, maxRightPanPx())
                    webView.translationX = -extraPanX
                    pinWebViewToMarginEdge(sx, sy)
                    onExtraPanChanged?.invoke(extraPanX)
                } else {
                    resetExtraPan()
                }
            }
        }
    }

    private fun pinWebViewToMarginEdge(sx: Int, sy: Int) {
        if (extraPanX < -0.5f && sx != 0) {
            adjustingScrollForMargin = true
            webView.scrollTo(0, sy)
            adjustingScrollForMargin = false
        } else if (extraPanX > 0.5f) {
            val maxSx = webView.maxHorizontalScrollPx()
            if (sx != maxSx) {
                adjustingScrollForMargin = true
                webView.scrollTo(maxSx, sy)
                adjustingScrollForMargin = false
            }
        }
    }

    override fun computeScroll() {
        super.computeScroll()
        if (::webView.isInitialized && canvasScroller.computeScrollOffset()) {
            val targetY = canvasScroller.currY
            if (targetY != webView.scrollY) {
                webView.scrollTo(webView.scrollX, targetY)
            }
            if (!canvasScroller.isFinished) {
                postInvalidateOnAnimation()
            }
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (::webView.isInitialized && ::inkOverlay.isInitialized) {
            if (canvasScroller.computeScrollOffset()) {
                val targetY = canvasScroller.currY
                if (targetY != webView.scrollY) {
                    webView.scrollTo(webView.scrollX, targetY)
                }
                if (!canvasScroller.isFinished) {
                    postInvalidateOnAnimation()
                }
            }
            val liveScale = webView.readLiveScale()
            if (!adjustingScrollForMargin && abs(liveScale - lastViewportScale) > 0.0005f) {
                reconcileMarginOnViewportChange(webView.scrollX, webView.scrollY, liveScale)
            }
            inkOverlay.syncViewportImmediate(
                webView.scrollX,
                webView.scrollY,
                liveScale,
                extraPanX,
                currentPaperLeft(),
                currentPaperWidth()
            )
        }
        super.dispatchDraw(canvas)
        if (!isCapturingFreeze) {
            freezeBitmap?.let { bmp ->
                if (!bmp.isRecycled) {
                    freezeDstRect.set(0, 0, width, height)
                    canvas.drawBitmap(bmp, null, freezeDstRect, null)
                }
            }
        }
        if (isPinching) {
            postInvalidateOnAnimation()
        }
    }

    fun resetExtraPan() {
        if (abs(extraPanX) < 0.5f) return
        extraPanX = 0f
        webView.translationX = 0f
        syncInkOverlayViewport(webView.scrollX, webView.scrollY, webView.currentScale)
        onExtraPanChanged?.invoke(0f)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (interactionMode == InteractionMode.ANNOTATE &&
            stylusButtonHandler?.isPencilScrollMotionEvent(event) == true
        ) {
            return true
        }
        val toolType = if (event.pointerCount > 0) event.getToolType(0) else MotionEvent.TOOL_TYPE_UNKNOWN
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            stylusButtonHandler?.onMotionEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                    isStylusHovering = true
                    lastStylusEventTime = SystemClock.uptimeMillis()
                    if (interactionMode == InteractionMode.ANNOTATE) {
                        inkOverlay.updateHover(true, event.x, event.y)
                        return true
                    }
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    isStylusHovering = false
                    inkOverlay.updateHover(false, event.x, event.y)
                    if (interactionMode == InteractionMode.ANNOTATE) {
                        return true
                    }
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (awaitingZoomFrame && (nextGesture.isNotEmpty() ||
                (event.actionMasked == MotionEvent.ACTION_DOWN && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER))) {
            nextGesture.addLast(MotionEvent.obtain(event))
            return true
        }
        return handleWorkspaceEvent(event)
    }

    override fun onDetachedFromWindow() {
        while (nextGesture.isNotEmpty()) nextGesture.removeFirst().recycle()
        clearFreezeSnapshot()
        super.onDetachedFromWindow()
    }

    private fun handleWorkspaceEvent(event: MotionEvent): Boolean {
        if (!::webView.isInitialized || !::inkOverlay.isInitialized) {
            return super.dispatchTouchEvent(event)
        }

        val actionIndex = event.actionIndex.coerceIn(0, (event.pointerCount - 1).coerceAtLeast(0))
        val actionTool = if (event.pointerCount > 0) event.getToolType(actionIndex) else MotionEvent.TOOL_TYPE_UNKNOWN
        val hasStylusPointer = (0 until event.pointerCount).any {
            val t = event.getToolType(it)
            t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER
        }
        val isStylusEvent = hasStylusPointer ||
            actionTool == MotionEvent.TOOL_TYPE_STYLUS ||
            actionTool == MotionEvent.TOOL_TYPE_ERASER

        if (isStylusEvent) {
            stylusButtonHandler?.onMotionEvent(event)
        }

        // Unified 2-finger pinch zoom (0.25x .. 3.5x) works identically in both ANNOTATE and BROWSE modes
        if (!isStylusEvent && !anchorResizeActive && !isStylusDrawing) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                pinchGestureActive = false
                hasPinchAnchor = false
                isPinching = false
            }
            if (event.pointerCount == 2 && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                clearFreezeSnapshot()
                lockPinchAnchor((event.getX(0) + event.getX(1)) / 2f, (event.getY(0) + event.getY(1)) / 2f)
            }
            unifiedScaleDetector.onTouchEvent(event)
            // Constant-span movement does not start Android's scale detector.
            if (event.pointerCount == 2 && hasPinchAnchor && !unifiedScaleDetector.isInProgress &&
                event.actionMasked == MotionEvent.ACTION_MOVE
            ) {
                val cx = (event.getX(0) + event.getX(1)) / 2f
                val cy = (event.getY(0) + event.getY(1)) / 2f
                if (pinchGestureActive || hypot(cx - pinchStartFocusX, cy - pinchStartFocusY) > touchSlop) {
                    pinchGestureActive = true
                    applyPinchPreview(settledZoom, cx, cy)
                }
            }
            if (event.pointerCount == 2 && event.actionMasked == MotionEvent.ACTION_POINTER_UP && pinchGestureActive) {
                commitPendingZoomIfNeeded()
            }
            if (event.pointerCount >= 2) {
                isPinching = true
                if (!canvasScroller.isFinished) canvasScroller.abortAnimation()
                recycleVelocityTracker()
                cancelWebViewGestureIfNeeded(event)
                return true
            } else if (isPinching || pinchGestureActive) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    commitPendingZoomIfNeeded()
                    isPinching = false
                    pinchGestureActive = false
                    hasPinchAnchor = false
                    fingerMode = FingerGestureMode.UNDECIDED
                }
                return true
            }
        }

        val browsing = interactionMode == InteractionMode.BROWSE
        if (browsing && (isStylusEvent || settledZoom <= 1f)) {
            webViewHasActiveGesture = event.actionMasked != MotionEvent.ACTION_UP &&
                event.actionMasked != MotionEvent.ACTION_CANCEL
            return dispatchToWebViewWithOffset(event)
        }

        // ANNOTATE MODE - Stylus goes directly to full-screen InkOverlayView
        if (isStylusEvent) {
            if (!canvasScroller.isFinished) canvasScroller.abortAnimation()
            recycleVelocityTracker()
            cancelWebViewGestureIfNeeded(event)
            palmRejectedFingerActive = false
            fingerMode = FingerGestureMode.UNDECIDED
            lastStylusEventTime = SystemClock.uptimeMillis()
            isStylusHovering = false
            isStylusDrawing = when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN -> true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> false
                else -> isStylusDrawing
            }
            val forceEraser = actionTool == MotionEvent.TOOL_TYPE_ERASER
            return inkOverlay.handleStylusTouch(event, forceEraser = forceEraser)
        }

        // Finger drawing mode
        if (!browsing && stylusConfig.allowFingerDraw) {
            cancelWebViewGestureIfNeeded(event)
            return inkOverlay.handleStylusTouch(event, forceEraser = false)
        }

        // Multi-layer Palm Rejection before handling finger gesture
        val now = SystemClock.uptimeMillis()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!canvasScroller.isFinished) {
                canvasScroller.abortAnimation()
            }
            palmRejectedFingerActive = !browsing && shouldRejectPalm(event, now, isInitialDown = true)
            if (palmRejectedFingerActive) {
                return true
            }

            if (!browsing && inkOverlay.tryHandleAnchorFrameFingerTouch(event)) {
                anchorResizeActive = true
                cancelWebViewGestureIfNeeded(event)
                return true
            }

            recycleVelocityTracker()
            velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
            downWebScrollY = webView.scrollY
            downCanvasX = webView.scrollX + extraPanX

            fingerMode = FingerGestureMode.UNDECIDED
            fingerDownX = event.x
            fingerDownY = event.y
            fingerLastY = event.y

            val paperLeft = currentPaperLeft() - extraPanX
            val paperRight = paperLeft + currentPaperWidth()
            startedInMargin = event.x < paperLeft || event.x > paperRight

            if (!startedInMargin) {
                webViewHasActiveGesture = true
                return dispatchToWebViewWithOffset(event)
            }
            return true
        }

        if (palmRejectedFingerActive) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                palmRejectedFingerActive = false
            }
            return true
        }

        if (!browsing && shouldRejectPalm(event, now, isInitialDown = false)) {
            cancelWebViewGestureIfNeeded(event)
            recycleVelocityTracker()
            palmRejectedFingerActive = true
            anchorResizeActive = false
            fingerMode = FingerGestureMode.UNDECIDED
            return true
        }

        if (anchorResizeActive) {
            val handled = inkOverlay.tryHandleAnchorFrameFingerTouch(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                anchorResizeActive = false
            }
            return handled
        }

        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - fingerLastY
                fingerLastY = event.y

                if (fingerMode == FingerGestureMode.UNDECIDED) {
                    val totalDx = event.x - fingerDownX
                    val totalDy = event.y - fingerDownY
                    if (hypot(totalDx, totalDy) > touchSlop) {
                        if (CanvasPan.horizontal(totalDx, totalDy)) {
                            val dir = if (totalDx < 0) 1 else -1
                            val canMarginPan = settledZoom > 1f || startedInMargin ||
                                abs(extraPanX) > 1f ||
                                !webView.canPanWebHorizontally(dir)
                            if (canMarginPan) {
                                cancelWebViewGestureIfNeeded(event)
                                fingerMode = FingerGestureMode.MARGIN_PAN
                            } else {
                                fingerMode = FingerGestureMode.WEBVIEW
                            }
                        } else {
                            fingerMode = if (startedInMargin) {
                                FingerGestureMode.MARGIN_VERTICAL_SCROLL
                            } else {
                                FingerGestureMode.WEBVIEW
                            }
                        }
                    }
                }

                when (fingerMode) {
                    FingerGestureMode.MARGIN_PAN -> {
                        // Compute from DOWN, so rounding and edge crossings cannot accumulate drift.
                        panTo(downCanvasX - (event.x - fingerDownX), downWebScrollY)
                        return true
                    }
                    FingerGestureMode.MARGIN_VERTICAL_SCROLL -> {
                        val maxY = maxVerticalScrollPx()
                        val targetY = (webView.scrollY - dy.toInt()).coerceIn(0, maxY)
                        webView.scrollTo(webView.scrollX, targetY)
                        return true
                    }
                    FingerGestureMode.WEBVIEW, FingerGestureMode.UNDECIDED -> {
                        if (!startedInMargin) {
                            return dispatchToWebViewWithOffset(event)
                        }
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val prevMode = fingerMode
                fingerMode = FingerGestureMode.UNDECIDED

                var yVelocity = 0f
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    velocityTracker?.let { vt ->
                        vt.computeCurrentVelocity(1000, maxFlingVelocity)
                        yVelocity = vt.yVelocity
                    }
                }
                recycleVelocityTracker()

                if (prevMode == FingerGestureMode.MARGIN_PAN) {
                    return true
                }
                if (prevMode == FingerGestureMode.MARGIN_VERTICAL_SCROLL) {
                    if (event.actionMasked == MotionEvent.ACTION_UP && abs(yVelocity) > minFlingVelocity) {
                        startDampedVerticalFling(yVelocity)
                    }
                    return true
                }

                // Main webpage vertical scroll: replace Chromium's slippery fling with our crisp damped fling
                val mainPageScrolled = abs(webView.scrollY - downWebScrollY) >= 4
                if (prevMode == FingerGestureMode.WEBVIEW && settledZoom > 1f &&
                    CanvasPan.horizontal(event.x - fingerDownX, event.y - fingerDownY)
                ) {
                    cancelWebViewGestureIfNeeded(event)
                    return true
                }
                if (!browsing && event.actionMasked == MotionEvent.ACTION_UP &&
                    !startedInMargin &&
                    prevMode == FingerGestureMode.WEBVIEW &&
                    mainPageScrolled
                ) {
                    cancelWebViewGestureIfNeeded(event)
                    if (abs(yVelocity) > minFlingVelocity) {
                        startDampedVerticalFling(yVelocity)
                    }
                    return true
                }

                webViewHasActiveGesture = false
                if (!startedInMargin) {
                    return dispatchToWebViewWithOffset(event)
                }
                return true
            }
        }
        return true
    }

    private fun maxVerticalScrollPx(): Int {
        @Suppress("DEPRECATION")
        return ((webView.contentHeight * webView.currentScale).toInt() - webView.height).coerceAtLeast(0)
    }

    private fun startDampedVerticalFling(yVelocityPxPerSec: Float) {
        val maxY = maxVerticalScrollPx()
        if (maxY <= 0) return
        val dampedVy = (-yVelocityPxPerSec * 0.72f).roundToInt()
        canvasScroller.fling(0, webView.scrollY, 0, dampedVy, 0, 0, 0, maxY)
        postInvalidateOnAnimation()
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun dispatchToWebViewWithOffset(event: MotionEvent): Boolean {
        val dx = extraPanX - currentPaperLeft()
        if (abs(dx) < 0.5f) {
            return webView.dispatchTouchEvent(event)
        }
        val shifted = MotionEvent.obtain(event)
        shifted.offsetLocation(dx, 0f)
        val handled = webView.dispatchTouchEvent(shifted)
        shifted.recycle()
        return handled
    }

    private fun shouldRejectPalm(event: MotionEvent, nowMs: Long, isInitialDown: Boolean): Boolean {
        if (isStylusDrawing) return true
        val sensitivity = stylusConfig.palmSensitivity
        if (sensitivity == PalmSensitivity.OFF) return false

        if (isInitialDown) {
            if (isStylusHovering) return true
            if (nowMs - lastStylusEventTime < stylusConfig.palmCooldownMs) return true
        }

        val threshold = sensitivity.touchMajorThresholdPx
        for (i in 0 until event.pointerCount) {
            val major = event.getTouchMajor(i)
            if (major > threshold) {
                return true
            }
        }
        return false
    }

    private fun cancelWebViewGestureIfNeeded(sourceEvent: MotionEvent) {
        if (!webViewHasActiveGesture) return
        webViewHasActiveGesture = false
        val cancel = MotionEvent.obtain(sourceEvent).apply {
            action = MotionEvent.ACTION_CANCEL
        }
        dispatchToWebViewWithOffset(cancel)
        cancel.recycle()
    }
}
