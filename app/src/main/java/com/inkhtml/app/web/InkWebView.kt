package com.inkhtml.app.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import kotlin.math.abs

class InkWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : WebView(context, attrs) {

    var currentScale: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
        private set

    var onViewportChangedListener: ((scrollX: Int, scrollY: Int, scale: Float) -> Unit)? = null

    private var defaultUserAgent: String? = null
    private var baseScale: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private var baseScaleCaptured: Boolean = false
    private var lastNotifiedScrollX: Int = Int.MIN_VALUE
    private var lastNotifiedScrollY: Int = Int.MIN_VALUE
    private var lastNotifiedScale: Float = -1f

    init {
        configureSettings()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSettings() {
        isFocusable = true
        isFocusableInTouchMode = true
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            defaultTextEncodingName = "UTF-8"
            offscreenPreRaster = true
        }

        defaultUserAgent = settings.userAgentString
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(this@InkWebView, true)
        }
    }

    fun setDesktopUserAgent(enabled: Boolean) {
        val base = defaultUserAgent ?: settings.userAgentString
        settings.userAgentString = if (enabled) {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        } else {
            base
        }
    }

    fun syncScaleFromCssViewport(viewWidthPx: Int, cssViewportWidth: Float) {
        if (viewWidthPx <= 0 || cssViewportWidth <= 10f) return
        val effective = (viewWidthPx.toFloat() / cssViewportWidth).coerceIn(0.25f, 15f)
        if (!baseScaleCaptured) {
            baseScale = effective
            baseScaleCaptured = true
        }
        currentScale = effective
        notifyViewportIfChanged(scrollX, scrollY, effective)
    }

    fun calibrateBaseScaleToLive() {
        val live = readLiveScale()
        if (live > 0.1f) {
            baseScale = live
            baseScaleCaptured = true
        }
    }

    fun resetBaseScale() {
        baseScaleCaptured = false
    }

    fun updateBaseAndCurrentScale(expectedScale: Float) {
        val clamped = expectedScale.coerceIn(0.25f, 15f)
        baseScale = clamped
        baseScaleCaptured = true
        currentScale = clamped
        notifyViewportIfChanged(scrollX, scrollY, clamped)
    }

    val currentBaseScale: Float
        get() = baseScale

    fun isZoomedIn(): Boolean = canZoomOut() && readLiveScale() > baseScale * 1.04f

    fun isAtMinimumZoom(): Boolean = !canZoomOut() || readLiveScale() <= baseScale * 1.03f

    fun maxHorizontalScrollPx(): Int {
        return (computeHorizontalScrollRange() - computeHorizontalScrollExtent()).coerceAtLeast(0)
    }

    fun canPanWebHorizontally(direction: Int): Boolean {
        val offset = computeHorizontalScrollOffset()
        val range = computeHorizontalScrollRange()
        val extent = computeHorizontalScrollExtent()
        return if (direction < 0) {
            offset > 2 || canScrollHorizontally(-1)
        } else {
            (offset + extent < range - 2) || canScrollHorizontally(1)
        }
    }

    fun readLiveScale(): Float {
        @Suppress("DEPRECATION")
        val raw = scale
        if (raw > 0.1f) {
            val live = raw.coerceIn(0.25f, 15f)
            currentScale = live
        }
        return currentScale
    }

    fun updateCurrentScale(newScale: Float) {
        val clamped = newScale.coerceIn(0.25f, 15f)
        currentScale = clamped
        notifyViewportIfChanged(scrollX, scrollY, clamped)
    }

    private fun notifyViewportIfChanged(sx: Int, sy: Int, sc: Float) {
        if (sx == lastNotifiedScrollX && sy == lastNotifiedScrollY && abs(sc - lastNotifiedScale) < 0.0005f) {
            return
        }
        lastNotifiedScrollX = sx
        lastNotifiedScrollY = sy
        lastNotifiedScale = sc
        onViewportChangedListener?.invoke(sx, sy, sc)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        val live = readLiveScale()
        notifyViewportIfChanged(l, t, live)
    }

    override fun computeScroll() {
        super.computeScroll()
        val live = readLiveScale()
        notifyViewportIfChanged(scrollX, scrollY, live)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val live = readLiveScale()
        notifyViewportIfChanged(scrollX, scrollY, live)
    }
}
