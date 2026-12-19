package com.inkhtml.app.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.PixelCopy
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.os.SystemClock
import com.inkhtml.app.web.ZoomSettlement
import kotlin.math.roundToInt
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inkhtml.app.InkHtmlApplication
import com.inkhtml.app.R
import com.inkhtml.app.databinding.ActivityReaderBinding
import com.inkhtml.app.export.HtmlExporter
import com.inkhtml.app.export.PdfAndImageExporter
import com.inkhtml.app.ink.InkOverlayView
import com.inkhtml.app.ink.StylusButtonHandler
import com.inkhtml.app.model.BrushSettings
import com.inkhtml.app.model.DocumentItem
import com.inkhtml.app.model.DocumentType
import com.inkhtml.app.model.DoubleTapAction
import com.inkhtml.app.model.FindMatchItem
import com.inkhtml.app.model.FindSearchResult
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InteractionMode
import com.inkhtml.app.model.MeasuredAnchorRect
import com.inkhtml.app.model.StylusConfig
import com.inkhtml.app.model.ToolType
import com.inkhtml.app.web.WebAnchorBridge
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderActivity : AppCompatActivity(), InkOverlayView.Listener, FloatingInkToolbar.Listener {

    private lateinit var binding: ActivityReaderBinding
    private val app by lazy { application as InkHtmlApplication }

    private lateinit var docItem: DocumentItem
    private lateinit var inkDoc: InkDocument
    private lateinit var stylusConfig: StylusConfig
    private lateinit var brushSettings: BrushSettings

    private lateinit var stylusButtonHandler: StylusButtonHandler
    private lateinit var webAnchorBridge: WebAnchorBridge

    private var interactionMode = InteractionMode.ANNOTATE
    private var currentRouteHash = ""
    private var isImmersive = false
    private var isToolbarDocked = false
    private var restoredInitialScroll = false
    private var initialPositionRestoreDone = false
    private var userInteractedSinceLoad = false
    private var lastWebViewWidth = 0
    private var pageLoadedOnce = false

    private var latestActivePanelKey = ""
    private var latestLayoutScrollYCss = 0f
    private var hasLatestLayoutScroll = false

    private var findResultAdapter: FindResultAdapter? = null
    private var findResultsExpanded = true
    private var latestFindResult = FindSearchResult()
    private var pendingFindRunnable: Runnable? = null

    private var lastSysTop = 0
    private var lastSysLeft = 0
    private var lastSysRight = 0
    private var topBarBaseLeft = 0
    private var topBarBaseRight = 0
    private var exitBaseTop = 0

    private var isInDockZone = false
    private var showingDockPromptHud = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val autoSaveRunnable = Runnable { saveDocumentNow() }
    private val scrollPositionSaveRunnable = Runnable {
        if (pageLoadedOnce && initialPositionRestoreDone) {
            saveDocumentNow()
        }
    }
    private val hideHudRunnable = Runnable { binding.hudCard.visibility = View.GONE }
    private val dockHintRunnable = Runnable { showDockMergePreview(true) }
    private val dockCommitRunnable = Runnable { commitDockFromHold() }
    private val dockedViewportRefreshRunnable = Runnable { adaptWebpageViewportAfterDockChange() }

    // Exporters
    private val exportHtmlLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/html")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        webAnchorBridge.captureFullHtml(binding.inkWebView) { rawHtml ->
            if (rawHtml.isNullOrBlank()) {
                Toast.makeText(this, "无法读取当前网页 HTML", Toast.LENGTH_SHORT).show()
                return@captureFullHtml
            }
            val snapshot = inkDoc.deepSnapshot()
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val exported = HtmlExporter.exportAnnotatedHtml(rawHtml, snapshot)
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(exported.toByteArray(Charsets.UTF_8))
                        } ?: error("无法写入文件")
                    }
                }
                res.onSuccess {
                    Toast.makeText(this@ReaderActivity, "已导出带批注的独立交互 HTML", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this@ReaderActivity, "导出失败：${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val exportPdfLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                PdfAndImageExporter.exportPdf(binding.inkWebView, binding.inkOverlayView, out)
            } ?: error("无法打开输出流")
            Toast.makeText(this, "PDF 导出成功", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "PDF 导出失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val exportPngLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("image/png")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use { out ->
                PdfAndImageExporter.exportLongPng(binding.inkWebView, binding.inkOverlayView, out)
            } ?: error("无法打开输出流")
            Toast.makeText(this, "长图 PNG 导出成功", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "长图导出失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private val exportJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val snapshot = inkDoc.deepSnapshot()
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val json = app.noteRepository.exportToJson(snapshot)
                    contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入文件")
                }
            }
            res.onSuccess {
                Toast.makeText(this@ReaderActivity, "笔迹 JSON 已导出", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this@ReaderActivity, "导出失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private val importJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    } ?: error("无法读取文件")
                    app.noteRepository.importFromJson(raw)
                }.getOrNull()
            }
            if (imported == null) {
                Toast.makeText(this@ReaderActivity, "JSON 格式无效", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val merged = inkDoc.copy(
                layers = imported.layers.toMutableList(),
                activeLayerId = imported.activeLayerId
            )
            inkDoc = merged
            binding.inkOverlayView.inkDocument = inkDoc
            binding.inkOverlayView.undoManager.clear()
            saveDocumentNow()
            refreshLayerButton()
            refreshAllDomAnchors()
            Toast.makeText(this@ReaderActivity, "已导入笔迹图层", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        isToolbarDocked = app.preferencesStore.isToolbarDocked()
        applySystemBarInsets()

        val resolvedDoc = resolveDocumentFromIntent(intent)
        if (resolvedDoc == null) {
            Toast.makeText(this, "无法打开文档", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        docItem = resolvedDoc
        stylusConfig = app.preferencesStore.getStylusConfig()
        brushSettings = app.preferencesStore.getBrushSettings()
        inkDoc = app.noteRepository.loadOrCreate(docItem.id, docItem.title)
        lastSubmitted = inkDoc.deepSnapshot()

        setupStylusHandler()
        setupAnchorBridge()
        setupWorkspace()
        setupTopBar()
        setupToolbarAndLasso()
        setupFindInPageBar()
        loadTargetUrl()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.findInPageCard.visibility == View.VISIBLE) {
                    closeFindBar()
                } else if (isImmersive) {
                    setImmersiveMode(false)
                } else {
                    finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (::inkDoc.isInitialized) {
            readerActive = true
            scheduleThumbnail()
        }
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(autoSaveRunnable)
        uiHandler.removeCallbacks(scrollPositionSaveRunnable)
        pendingFindRunnable?.let { uiHandler.removeCallbacks(it) }
        cancelDockHoldTimer()
        uiHandler.removeCallbacks(dockedViewportRefreshRunnable)
        if (::inkDoc.isInitialized) {
            saveDocumentNow()
            readerActive = false
            uiHandler.removeCallbacks(thumbnailRunnable)
            uiHandler.removeCallbacks(domInkSyncRunnable)
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(autoSaveRunnable)
        uiHandler.removeCallbacks(scrollPositionSaveRunnable)
        pendingFindRunnable?.let { uiHandler.removeCallbacks(it) }
        uiHandler.removeCallbacks(dockHintRunnable)
        uiHandler.removeCallbacks(dockCommitRunnable)
        uiHandler.removeCallbacks(dockedViewportRefreshRunnable)
        if (::stylusButtonHandler.isInitialized) {
            stylusButtonHandler.unregisterVendorReceivers(this)
        }
        zoomSettlement.cancel()
        uiHandler.removeCallbacksAndMessages(null)
        binding.inkWebView.destroy()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::stylusButtonHandler.isInitialized) {
            if (stylusButtonHandler.onKeyEvent(event)) {
                return true
            }
            if (interactionMode == InteractionMode.ANNOTATE && stylusButtonHandler.isPencilNavigationKeyEvent(event)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (interactionMode == InteractionMode.ANNOTATE &&
            ::stylusButtonHandler.isInitialized &&
            stylusButtonHandler.isPencilScrollMotionEvent(ev)
        ) {
            return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            userInteractedSinceLoad = true
            if (!binding.workspaceContainer.awaitingZoomFrame) {
                zoomSettlement.cancel()
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN &&
            ::binding.isInitialized &&
            binding.floatingToolbar.isPopoverVisible() &&
            !binding.floatingToolbar.isPointInsideToolbar(ev.rawX, ev.rawY)
        ) {
            binding.floatingToolbar.hidePopover()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun resolveDocumentFromIntent(intent: Intent): DocumentItem? {
        val docId = intent.getStringExtra(EXTRA_DOC_ID)
        if (!docId.isNullOrBlank()) {
            return app.libraryRepository.getDocument(docId)
        }
        val uri: Uri? = intent.data
        if (uri != null) {
            return runCatching { app.libraryRepository.importLocalHtmlFile(uri) }.getOrNull()
        }
        return null
    }

    private fun setupStylusHandler() {
        stylusButtonHandler = StylusButtonHandler { _ ->
            runOnUiThread { handleStylusDoubleTap() }
        }
        stylusButtonHandler.config = stylusConfig
        stylusButtonHandler.registerVendorReceivers(this)
    }

    private fun applySystemBarInsets() {
        WindowCompat.getInsetsController(window, binding.root).isAppearanceLightStatusBars = true
        topBarBaseLeft = binding.topBar.paddingLeft
        topBarBaseRight = binding.topBar.paddingRight
        exitBaseTop = (binding.btnExitImmersive.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: dp(12)

        syncHeaderAndToolbarLayout()

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sys = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            lastSysTop = sys.top
            lastSysLeft = sys.left
            lastSysRight = sys.right
            syncHeaderAndToolbarLayout()
            insets
        }
    }

    private fun syncHeaderAndToolbarLayout() {
        val barBaseH = if (isToolbarDocked) dp(46) else dp(56)
        binding.topBar.setPadding(
            topBarBaseLeft + lastSysLeft,
            lastSysTop,
            topBarBaseRight + lastSysRight,
            0
        )
        binding.topBar.layoutParams = binding.topBar.layoutParams.apply {
            height = barBaseH + lastSysTop
        }
        binding.topBar.visibility = if (isImmersive) View.GONE else View.VISIBLE
        binding.dockDivider.visibility = if (isToolbarDocked && !isImmersive) View.VISIBLE else View.GONE
        binding.dockedToolbarSlot.visibility = if (isToolbarDocked) View.VISIBLE else View.GONE

        binding.floatingToolbar.setDockedMode(isToolbarDocked)

        (binding.floatingToolbar.layoutParams as? ConstraintLayout.LayoutParams)?.let { lp ->
            if (isToolbarDocked) {
                lp.width = 0
                lp.marginStart = lastSysLeft
                lp.marginEnd = lastSysRight
                lp.topMargin = if (isImmersive) 0 else (barBaseH + lastSysTop + dp(1))
            } else {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.marginStart = dp(8) + lastSysLeft
                lp.marginEnd = dp(8) + lastSysRight
                lp.topMargin = if (isImmersive) dp(12) else (barBaseH + lastSysTop + dp(10))
            }
            binding.floatingToolbar.layoutParams = lp
        }

        (binding.lassoActionBar.layoutParams as? ConstraintLayout.LayoutParams)?.let { lp ->
            val desiredTop = if (isToolbarDocked) dp(12) else dp(74)
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                binding.lassoActionBar.layoutParams = lp
            }
        }

        (binding.btnExitImmersive.layoutParams as? ConstraintLayout.LayoutParams)?.let { lp ->
            lp.topMargin = if (isToolbarDocked) dp(58) else (exitBaseTop + lastSysTop)
            binding.btnExitImmersive.layoutParams = lp
        }

        binding.topHeaderContainer.requestLayout()
        binding.floatingToolbar.post {
            if (!isToolbarDocked) {
                restoreSavedToolbarPosition()
            }
            adaptWebpageViewportAfterDockChange()
        }
        uiHandler.removeCallbacks(dockedViewportRefreshRunnable)
        uiHandler.postDelayed(dockedViewportRefreshRunnable, 180L)
    }

    private fun adaptWebpageViewportAfterDockChange() {
        if (!::inkDoc.isInitialized) return
        binding.inkOverlayView.syncViewport(
            binding.inkWebView.scrollX,
            binding.inkWebView.scrollY,
            binding.inkWebView.currentScale,
            binding.workspaceContainer.extraPanX
        )
        if (::webAnchorBridge.isInitialized) {
            refreshAllDomAnchors()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setupAnchorBridge() {
        webAnchorBridge = WebAnchorBridge(
            onAnchorResolved = { strokeId, layerId, anchor ->
                binding.inkOverlayView.attachAnchorToStroke(strokeId, layerId, anchor)
                refreshAllDomAnchors()
            },
            onAnchorsMeasured = { rects: Map<String, MeasuredAnchorRect> ->
                binding.inkOverlayView.updateMeasuredAnchors(rects)
            },
            onRouteHashChanged = { hash ->
                currentRouteHash = hash
                if (inkDoc.autoSwitchLayerByHash) {
                    val matched = inkDoc.layers.firstOrNull { it.routeHash == hash }
                    if (matched != null && matched.id != inkDoc.activeLayerId) {
                        inkDoc = inkDoc.copy(activeLayerId = matched.id)
                        binding.inkOverlayView.inkDocument = inkDoc
                        refreshLayerButton()
                        showHud("已自动切换到图层：${matched.name}")
                    }
                }
            },
            onCssViewportWidthMeasured = { cssViewportWidth ->
                if (cssViewportWidth > 10f && binding.inkWebView.width > 0) {
                    // JS metrics can arrive after a newer scroll or zoom. Use the scale
                    // belonging to the current WebView frame, not the queued CSS width.
                    binding.inkWebView.updateCurrentScale(binding.inkWebView.readLiveScale())
                    binding.inkOverlayView.updateBaseScale(binding.inkWebView.currentBaseScale)
                }
            }
        )
        webAnchorBridge.onRequestDomRefresh = { refreshAllDomAnchors() }
        webAnchorBridge.onLayoutScrollChanged = { lx, ly ->
            latestLayoutScrollYCss = ly.coerceAtLeast(0f)
            hasLatestLayoutScroll = true
            binding.inkOverlayView.updateLayoutScroll(lx, ly)
            if (pageLoadedOnce && initialPositionRestoreDone) {
                scheduleScrollPositionSave()
            }
        }
        webAnchorBridge.onDomRenderedInkChanged = { strokeIds, paperSelectors ->
            binding.inkOverlayView.updateDomRenderedInk(strokeIds, paperSelectors)
        }
        webAnchorBridge.onFindResultsUpdated = { result ->
            updateFindResultsUi(result)
        }
        webAnchorBridge.onReadingStateChanged = { panelKey, docScrollYCss ->
            latestActivePanelKey = panelKey
            if (docScrollYCss > 0f || !hasLatestLayoutScroll) {
                latestLayoutScrollYCss = docScrollYCss.coerceAtLeast(0f)
                hasLatestLayoutScroll = true
            }
            if (pageLoadedOnce && initialPositionRestoreDone) {
                scheduleScrollPositionSave()
            }
        }
    }

    private val domInkSyncRunnable = Runnable { syncDomInkNow() }

    private fun scheduleDomInkSync(immediate: Boolean = false) {
        uiHandler.removeCallbacks(domInkSyncRunnable)
        if (immediate) {
            uiHandler.post(domInkSyncRunnable)
        } else {
            uiHandler.postDelayed(domInkSyncRunnable, 16)
        }
    }

    private fun syncDomInkNow() {
        if (isFinishing || isDestroyed || !pageLoadedOnce || !::inkDoc.isInitialized || !::webAnchorBridge.isInitialized) return
        val pageWidthCss = if (inkDoc.lockedLayoutWidthCss > 50f) {
            inkDoc.lockedLayoutWidthCss
        } else if (binding.inkWebView.width > 0) {
            binding.inkWebView.width / binding.inkWebView.currentScale.coerceAtLeast(1f)
        } else {
            0f
        }
        webAnchorBridge.syncDomInk(
            webView = binding.inkWebView,
            doc = inkDoc,
            inkVisible = binding.inkOverlayView.inkVisible,
            highlighterMask = binding.inkOverlayView.highlighterMaskMode,
            selectedStrokeIds = binding.inkOverlayView.getSelectedStrokeIds(),
            nativeStrokeIds = binding.inkOverlayView.getNativeStrokeIds(),
            pageWidthCss = pageWidthCss
        )
    }

    private fun setupWorkspace() {
        binding.workspaceContainer.attachChildren(binding.inkWebView, binding.inkOverlayView)
        binding.workspaceContainer.stylusConfig = stylusConfig
        binding.workspaceContainer.stylusButtonHandler = stylusButtonHandler
        binding.workspaceContainer.interactionMode = interactionMode

        binding.inkOverlayView.listener = this
        binding.inkOverlayView.onDomInkNeedsSync = { scheduleDomInkSync(immediate = false) }
        binding.inkOverlayView.inkDocument = inkDoc
        binding.inkOverlayView.brushSettings = brushSettings
        binding.inkOverlayView.autoDomAnchor = stylusConfig.autoDomAnchor
        binding.inkOverlayView.showHoverCursor = stylusConfig.showHoverCursor
        binding.inkOverlayView.showAnchorFrames = stylusConfig.showAnchorFrames
        binding.inkOverlayView.anchorFrameRevealStrokeCount = stylusConfig.anchorFrameRevealStrokeCount

        binding.workspaceContainer.onExtraPanChanged = { panX ->
            if (abs(panX) > 12f) {
                binding.btnResetMarginPan.text = if (panX > 0f) "右侧留白 · 点此回正" else "左侧留白 · 点此回正"
                binding.btnResetMarginPan.visibility = View.VISIBLE
            } else {
                binding.btnResetMarginPan.visibility = View.GONE
            }
        }
        binding.btnResetMarginPan.setOnClickListener {
            binding.workspaceContainer.resetExtraPan()
        }

        binding.workspaceContainer.onSettledZoomCommitted = { targetW, targetZ, anchorDocCssX, anchorDocCssY, anchorFocusX, anchorFocusY ->
            if (pageLoadedOnce && targetW > 0) {
                applyViewportLockForWidth(
                    targetWebViewWidthPx = targetW,
                    targetCanvasZoom = targetZ,
                    preserveDocScrollX = anchorDocCssX,
                    preserveDocScrollY = anchorDocCssY,
                    anchorFocusX = anchorFocusX,
                    anchorFocusY = anchorFocusY
                )
                if (initialPositionRestoreDone) {
                    scheduleScrollPositionSave()
                }
            }
        }

        binding.inkWebView.setDesktopUserAgent(stylusConfig.desktopUserAgent)
        binding.inkWebView.addJavascriptInterface(webAnchorBridge, WebAnchorBridge.JS_INTERFACE_NAME)
        binding.workspaceContainer.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val newW = right - left
            if (newW > 0 && newW != lastWebViewWidth) {
                val prevW = lastWebViewWidth
                val oldDocScrollY = if (prevW > 0) {
                    binding.inkWebView.scrollY / binding.inkWebView.currentScale.coerceAtLeast(0.1f)
                } else {
                    null
                }
                lastWebViewWidth = newW
                if (prevW > 0 && pageLoadedOnce) {
                    val workspace = binding.workspaceContainer
                    val zoom = workspace.canvasZoom
                    val oldLeft = (prevW - (prevW * minOf(zoom, 1f)).roundToInt()) * 0.5f
                    val web = binding.inkWebView
                    val docX = (web.scrollX + workspace.extraPanX + prevW * 0.5f - oldLeft) /
                        web.currentScale.coerceAtLeast(0.1f)
                    applyViewportLockForWidth(
                        targetWebViewWidthPx = workspace.setCanvasZoomOut(zoom),
                        targetCanvasZoom = zoom,
                        preserveDocScrollX = docX, preserveDocScrollY = oldDocScrollY,
                        anchorFocusX = newW * 0.5f
                    )
                }
            }
        }
        binding.inkWebView.webChromeClient = WebChromeClient()
        binding.inkWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                binding.inkWebView.updateCurrentScale(newScale)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageLoadedOnce = true
                binding.inkOverlayView.updateDomRenderedInk(emptySet(), emptySet())
                webAnchorBridge.installInWebView(binding.inkWebView)

                if (!restoredInitialScroll) {
                    restoredInitialScroll = true
                    userInteractedSinceLoad = false
                    initialPositionRestoreDone = false

                    val savedPanelKey = inkDoc.lastActivePanelKey
                    val savedDocScrollY = resolveSavedDocScrollYCss(inkDoc)
                    val savedZoom = resolveSavedCanvasZoom(inkDoc)

                    if (savedPanelKey.isNotBlank()) {
                        latestActivePanelKey = savedPanelKey
                        webAnchorBridge.restoreActivePanel(binding.inkWebView, savedPanelKey)
                    }
                    webAnchorBridge.applyAllDomSpacers(binding.inkWebView, inkDoc.anchorExpansions)
                    applyViewportLockForCurrentWidth(
                        preserveDocScrollY = savedDocScrollY.takeIf { it > 0.5f },
                        preferredCanvasZoom = savedZoom
                    )
                    syncDomInkNow()

                    uiHandler.postDelayed({
                        if (!userInteractedSinceLoad && savedDocScrollY > 0.5f) {
                            val liveScale = binding.inkWebView.readLiveScale().coerceAtLeast(0.1f)
                            binding.inkWebView.scrollTo(0, (savedDocScrollY * liveScale).toInt().coerceAtLeast(0))
                            webAnchorBridge.scrollToDocYCss(binding.inkWebView, savedDocScrollY)
                        }
                        initialPositionRestoreDone = true
                        refreshAllDomAnchors()
                        syncDomInkNow()
                    }, 320)
                } else {
                    applyViewportLockForCurrentWidth()
                    webAnchorBridge.applyAllDomSpacers(binding.inkWebView, inkDoc.anchorExpansions)
                    syncDomInkNow()
                    initialPositionRestoreDone = true
                    uiHandler.postDelayed({
                        refreshAllDomAnchors()
                        syncDomInkNow()
                    }, 240)
                }
            }
        }
    }

    private fun ensureLockedLayoutWidth(): Float {
        if (inkDoc.lockedLayoutWidthCss > 10f) {
            return inkDoc.lockedLayoutWidthCss
        }
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val dm = resources.displayMetrics
        val portraitDp = minOf(dm.widthPixels, dm.heightPixels) / density
        val locked = if (inkDoc.totalStrokeCount() > 0) {
            portraitDp
        } else if (binding.inkWebView.width > 0) {
            binding.inkWebView.width / density
        } else {
            portraitDp
        }
        inkDoc = inkDoc.copy(lockedLayoutWidthCss = locked)
        binding.inkOverlayView.inkDocument = inkDoc
        scheduleAutoSave()
        return locked
    }

    private val zoomSettlement = ZoomSettlement()

    private fun applyViewportLockForCurrentWidth(
        preserveDocScrollY: Float? = null,
        preferredCanvasZoom: Float? = null
    ) {
        val containerW = binding.workspaceContainer.width
        if (containerW <= 0) {
            binding.workspaceContainer.post {
                applyViewportLockForCurrentWidth(preserveDocScrollY, preferredCanvasZoom)
            }
            return
        }
        val lockedW = ensureLockedLayoutWidth()
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val containerWDp = containerW / density

        // Restore explicit saved zoom if available; otherwise in tablet landscape viewing a portrait-locked page,
        // start at comfortable 1:1 physical width (native WebView width = portrait width, full height, zero hardware clip)
        val targetZ: Float
        val targetW: Int
        if (preferredCanvasZoom != null && preferredCanvasZoom in 0.25f..3.5f) {
            targetZ = preferredCanvasZoom
            targetW = binding.workspaceContainer.setCanvasZoomOut(targetZ).takeIf { it > 0 } ?: containerW
        } else if (containerWDp > lockedW * 1.15f) {
            targetZ = (lockedW / containerWDp).coerceIn(0.62f, 1.0f)
            targetW = binding.workspaceContainer.setCanvasZoomOut(targetZ).takeIf { it > 0 } ?: containerW
        } else {
            targetZ = 1.0f
            targetW = binding.workspaceContainer.resetCanvasZoomOut().takeIf { it > 0 } ?: containerW
        }

        applyViewportLockForWidth(
            targetWebViewWidthPx = targetW,
            targetCanvasZoom = targetZ,
            preserveDocScrollX = null,
            preserveDocScrollY = preserveDocScrollY,
            anchorFocusX = 0f,
            anchorFocusY = 0f
        )
    }

    private fun applyViewportLockForWidth(
        targetWebViewWidthPx: Int,
        targetCanvasZoom: Float = 1.0f,
        preserveDocScrollX: Float? = null,
        preserveDocScrollY: Float? = null,
        anchorFocusX: Float = 0f,
        anchorFocusY: Float = 0f
    ) {
        if (targetWebViewWidthPx <= 0) return
        val lockedW = ensureLockedLayoutWidth()
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val viewWDp = targetWebViewWidthPx / density
        val zoomExtra = targetCanvasZoom.coerceIn(1.0f, 3.5f)
        val fitScalePx = (targetWebViewWidthPx.toFloat() / lockedW.roundToInt()).coerceIn(0.25f, 15f)
        val expectedScale = (fitScalePx * zoomExtra).coerceIn(0.25f, 15f)

        val request = zoomSettlement.begin()
        binding.inkWebView.resetBaseScale()
        binding.inkWebView.updateBaseAndCurrentScale(fitScalePx)
        binding.inkWebView.updateCurrentScale(expectedScale)
        binding.inkOverlayView.updateBaseScale(fitScalePx)

        val web = binding.inkWebView
        fun applyTargetScroll(scale: Float) {
            if (preserveDocScrollX != null && preserveDocScrollY != null) {
                binding.workspaceContainer.restoreZoomFocus(
                    preserveDocScrollX, preserveDocScrollY, anchorFocusX, anchorFocusY, scale
                )
            } else {
                val y = preserveDocScrollY?.let { (it * scale).roundToInt().coerceAtLeast(0) } ?: web.scrollY
                web.scrollTo(0, y)
            }
        }

        val started = SystemClock.uptimeMillis()
        fun settle() {
            if (!zoomSettlement.pending(request) || isFinishing || isDestroyed) return
            val live = web.readLiveScale()
            val elapsed = SystemClock.uptimeMillis() - started
            if (elapsed >= 420L) {
                // The preview timeout is imminent. Never pull back an already visible page.
                binding.workspaceContainer.clearFreezeSnapshot()
                return
            }
            if (!zoomSettlement.commit(request, expectedScale, live, elapsed)) {
                web.postOnAnimation { settle() }
                return
            }
            web.updateCurrentScale(live)
            applyTargetScroll(live)
            web.postVisualStateCallback(request, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (!zoomSettlement.current(requestId) || isFinishing || isDestroyed) return
                    binding.workspaceContainer.clearFreezeSnapshot()
                    refreshAllDomAnchors()
                }
            })
        }
        web.doOnLayout {
            if (!zoomSettlement.pending(request) || isFinishing || isDestroyed) return@doOnLayout
            webAnchorBridge.applyLockedViewport(web, lockedW, viewWDp, zoomExtra)
            // A resized WebView can still report its previous content bounds until
            // Chromium presents the new layout. Sample the scale after that frame.
            web.postVisualStateCallback(request, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (zoomSettlement.pending(requestId) && !isFinishing && !isDestroyed) {
                        web.postOnAnimation { settle() }
                    }
                }
            })
        }
    }

    private fun setupTopBar() {
        binding.tvAddressOrTitle.text = docItem.title
        refreshLayerButton()

        binding.btnBackHome.setOnClickListener {
            finish()
        }
        binding.btnWebBack.setOnClickListener {
            if (binding.inkWebView.canGoBack()) binding.inkWebView.goBack()
        }
        binding.btnWebForward.setOnClickListener {
            if (binding.inkWebView.canGoForward()) binding.inkWebView.goForward()
        }
        binding.btnWebReload.setOnClickListener {
            binding.inkWebView.reload()
        }

        if (docItem.type == DocumentType.LOCAL_FOLDER && docItem.htmlCandidates.size > 1) {
            binding.btnSwitchEntry.visibility = View.VISIBLE
            binding.btnSwitchEntry.setOnClickListener { showEntryChooserDialog() }
        }

        binding.btnLayers.setOnClickListener {
            Dialogs.showLayerManagerDialog(
                context = this,
                doc = inkDoc,
                currentRouteHash = currentRouteHash,
                onClearActiveLayer = { confirmClearActiveLayer() }
            ) { updated ->
                inkDoc = updated
                binding.inkOverlayView.inkDocument = inkDoc
                refreshLayerButton()
                scheduleDomInkSync(immediate = true)
                scheduleAutoSave()
            }
        }

        binding.btnExport.setOnClickListener {
            Dialogs.showExportDialog(
                context = this,
                onExportHtml = { exportHtmlLauncher.launch("${docItem.title}_annotated.html") },
                onExportPdf = { exportPdfLauncher.launch("${docItem.title}.pdf") },
                onExportPng = { exportPngLauncher.launch("${docItem.title}.png") },
                onExportJson = { exportJsonLauncher.launch("${docItem.title}_notes.json") },
                onImportJson = { importJsonLauncher.launch(arrayOf("application/json", "*/*")) }
            )
        }

        binding.btnStylusSettings.setOnClickListener {
            Dialogs.showStylusSettingsDialog(this, stylusConfig, stylusButtonHandler) { updated ->
                val uaChanged = updated.desktopUserAgent != stylusConfig.desktopUserAgent
                stylusConfig = updated
                app.preferencesStore.saveStylusConfig(updated)
                stylusButtonHandler.config = updated
                binding.workspaceContainer.stylusConfig = updated
                if (uaChanged) {
                    binding.inkWebView.setDesktopUserAgent(updated.desktopUserAgent)
                    binding.inkWebView.reload()
                }
            }
        }

        binding.btnImmersive.setOnClickListener { setImmersiveMode(true) }
        binding.btnExitImmersive.setOnClickListener { setImmersiveMode(false) }
    }

    private fun setupToolbarAndLasso() {
        binding.floatingToolbar.listener = this
        binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
        binding.floatingToolbar.setUndoRedoEnabled(
            binding.inkOverlayView.undoManager.canUndo,
            binding.inkOverlayView.undoManager.canRedo
        )
        binding.floatingToolbar.post { restoreSavedToolbarPosition() }

        binding.btnLassoRecolor.setOnClickListener {
            Dialogs.showColorPickerDialog(this, brushSettings.penColor) { color ->
                binding.inkOverlayView.recolorSelectedStrokes(color)
            }
        }
        binding.btnLassoDuplicate.setOnClickListener {
            binding.inkOverlayView.duplicateSelectedStrokes()
        }
        binding.btnLassoDelete.setOnClickListener {
            binding.inkOverlayView.deleteSelectedStrokes()
        }
        binding.btnLassoDone.setOnClickListener {
            binding.inkOverlayView.clearLassoSelection()
        }
    }

    private fun loadTargetUrl() {
        val url = when (docItem.type) {
            DocumentType.WEB_URL -> docItem.sourceUriOrUrl
            DocumentType.LOCAL_FILE, DocumentType.LOCAL_FOLDER, DocumentType.SAMPLE -> {
                app.localHtmlServer.buildDocumentUrl(docItem.id, docItem.entryFile)
            }
        }
        binding.inkWebView.loadUrl(url)
    }

    private fun showEntryChooserDialog() {
        val candidates = docItem.htmlCandidates.toTypedArray()
        val currentIdx = candidates.indexOf(docItem.entryFile).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("选择文件夹内的 HTML 页面")
            .setSingleChoiceItems(candidates, currentIdx) { dialog, which ->
                val selected = candidates[which]
                docItem = docItem.copy(entryFile = selected)
                app.libraryRepository.updateEntryFile(docItem.id, selected)
                restoredInitialScroll = false
                initialPositionRestoreDone = false
                latestActivePanelKey = ""
                hasLatestLayoutScroll = false
                loadTargetUrl()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleStylusDoubleTap() {
        if (stylusConfig.hapticFeedback) {
            binding.workspaceContainer.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
        when (stylusConfig.doubleTapAction) {
            DoubleTapAction.TOGGLE_PEN_ERASER -> {
                if (interactionMode == InteractionMode.BROWSE) {
                    interactionMode = InteractionMode.ANNOTATE
                    binding.workspaceContainer.interactionMode = interactionMode
                }
                val nextTool = if (brushSettings.activeTool == ToolType.ERASER) {
                    brushSettings.lastPenTool
                } else {
                    ToolType.ERASER
                }
                brushSettings = brushSettings.copy(activeTool = nextTool)
                app.preferencesStore.saveBrushSettings(brushSettings)
                binding.inkOverlayView.brushSettings = brushSettings
                binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
                showHud(if (nextTool == ToolType.ERASER) "已切换：橡皮擦" else "已切换：${toolLabel(nextTool)}")
            }
            DoubleTapAction.CYCLE_TOOLS -> {
                val order = listOf(ToolType.FOUNTAIN_PEN, ToolType.HIGHLIGHTER, ToolType.ERASER)
                val idx = order.indexOf(brushSettings.activeTool)
                val next = order[(idx + 1) % order.size]
                val lastPen = if (next != ToolType.ERASER) next else brushSettings.lastPenTool
                brushSettings = brushSettings.copy(activeTool = next, lastPenTool = lastPen)
                app.preferencesStore.saveBrushSettings(brushSettings)
                binding.inkOverlayView.brushSettings = brushSettings
                binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
                showHud("已切换：${toolLabel(next)}")
            }
            DoubleTapAction.TOGGLE_BROWSE_MODE -> {
                val nextMode = if (interactionMode == InteractionMode.ANNOTATE) {
                    InteractionMode.BROWSE
                } else {
                    InteractionMode.ANNOTATE
                }
                onModeChanged(nextMode)
                binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
                showHud("模式：${nextMode.displayName}")
            }
            DoubleTapAction.UNDO -> {
                if (binding.inkOverlayView.performUndo()) {
                    showHud("已撤销上一笔")
                }
            }
        }
    }

    private fun toolLabel(tool: ToolType): String = when (tool) {
        ToolType.FOUNTAIN_PEN -> "钢笔"
        ToolType.BALLPOINT -> "圆珠笔"
        ToolType.HIGHLIGHTER -> "荧光笔"
        ToolType.SHAPE -> "图形笔"
        ToolType.ERASER -> "橡皮擦"
        ToolType.LASSO -> "套索"
    }

    private fun showHud(msg: String) {
        showingDockPromptHud = false
        uiHandler.removeCallbacks(hideHudRunnable)
        binding.tvHudMessage.text = msg
        binding.hudCard.visibility = View.VISIBLE
        uiHandler.postDelayed(hideHudRunnable, 1300)
    }

    private fun showDockMergePreview(active: Boolean) {
        binding.dockHighlightBar.visibility = if (active) View.VISIBLE else View.GONE
        binding.topBar.setBackgroundColor(
            if (active) Color.parseColor("#EFF6FF") else ContextCompat.getColor(this, R.color.surface_card)
        )
        if (active) {
            showingDockPromptHud = true
            uiHandler.removeCallbacks(hideHudRunnable)
            binding.tvHudMessage.text = "继续按住以融合到顶栏…"
            binding.hudCard.visibility = View.VISIBLE
        } else if (showingDockPromptHud) {
            showingDockPromptHud = false
            binding.hudCard.visibility = View.GONE
        }
    }

    private fun cancelDockHoldTimer() {
        isInDockZone = false
        uiHandler.removeCallbacks(dockHintRunnable)
        uiHandler.removeCallbacks(dockCommitRunnable)
        showDockMergePreview(false)
    }

    private fun commitDockFromHold() {
        cancelDockHoldTimer()
        if (isToolbarDocked) return
        isToolbarDocked = true
        app.preferencesStore.setToolbarDocked(true)
        binding.floatingToolbar.finishDragDueToDock()
        syncHeaderAndToolbarLayout()
        if (!::stylusConfig.isInitialized || stylusConfig.hapticFeedback) {
            binding.workspaceContainer.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
        showHud("已融合到顶栏 · 拖住把手下拉可分离")
    }

    private fun setImmersiveMode(enabled: Boolean) {
        isImmersive = enabled
        cancelDockHoldTimer()
        binding.btnExitImmersive.visibility = if (enabled) View.VISIBLE else View.GONE

        val controller = WindowCompat.getInsetsController(window, binding.root)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
        syncHeaderAndToolbarLayout()
        ViewCompat.requestApplyInsets(binding.root)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding.floatingToolbar.post {
            if (!isToolbarDocked) {
                restoreSavedToolbarPosition()
            }
            adaptWebpageViewportAfterDockChange()
        }
    }

    private fun restoreSavedToolbarPosition() {
        if (isToolbarDocked) return
        val saved = app.preferencesStore.getToolbarPosition() ?: return
        binding.floatingToolbar.applySavedPosition(saved.first, saved.second)
    }

    private fun refreshLayerButton() {
        val layer = inkDoc.activeLayer()
        val label = "${layer.name} (${layer.strokes.size})"
        if (binding.btnLayers.text.toString() != label) binding.btnLayers.text = label
    }

    private fun refreshAllDomAnchors() {
        val selectors = (
            inkDoc.layers.flatMap { it.strokes }.mapNotNull { it.anchor?.selector } +
                inkDoc.anchorExpansions.keys
            ).distinct()
        webAnchorBridge.refreshAnchorSelectors(binding.inkWebView, selectors)
    }

    private fun scheduleAutoSave() {
        scheduleThumbnail()
        uiHandler.removeCallbacks(autoSaveRunnable)
        uiHandler.postDelayed(autoSaveRunnable, 600)
    }

    private fun scheduleScrollPositionSave() {
        scheduleThumbnail()
        uiHandler.removeCallbacks(scrollPositionSaveRunnable)
        uiHandler.postDelayed(scrollPositionSaveRunnable, 1200)
    }

    private fun captureReadingPositionIntoDoc() {
        if (!pageLoadedOnce || (!initialPositionRestoreDone && !userInteractedSinceLoad)) return
        val liveScale = binding.inkWebView.readLiveScale().coerceAtLeast(0.1f)
        val nativeDocScrollY = (binding.inkWebView.scrollY / liveScale).coerceAtLeast(0f)
        val docScrollYCss = if (hasLatestLayoutScroll && abs(latestLayoutScrollYCss - nativeDocScrollY) < 40f) {
            latestLayoutScrollYCss
        } else {
            nativeDocScrollY
        }.coerceAtLeast(0f)
        val canvasZoom = binding.workspaceContainer.canvasZoom.coerceIn(0.25f, 3.5f)
        val panelKey = latestActivePanelKey.ifBlank { inkDoc.lastActivePanelKey }
        inkDoc = inkDoc.copy(
            lastScrollX = binding.inkWebView.scrollX,
            lastScrollY = binding.inkWebView.scrollY,
            lastScale = liveScale,
            lastDocScrollYCss = docScrollYCss,
            lastCanvasZoom = canvasZoom,
            lastActivePanelKey = panelKey
        )
    }

    private var readerActive = false
    private var lastSubmitted: InkDocument? = null

    private fun saveDocumentNow() {
        if (!readerActive) return
        captureReadingPositionIntoDoc()
        if (inkDoc == lastSubmitted) return
        // Only freeze the mutable lists on the UI thread. The repository outlives this Activity.
        val snapshot = inkDoc.deepSnapshot()
        lastSubmitted = snapshot
        app.noteRepository.enqueueSave(snapshot)
        app.libraryRepository.enqueueStats(snapshot.docId, snapshot.totalStrokeCount(), binding.inkWebView.title)
    }

    // Copy an already composited frame while idle. Never invoke WebView.draw() on exit.
    private fun scheduleThumbnail() {
        uiHandler.removeCallbacks(thumbnailRunnable)
        if (readerActive) uiHandler.postDelayed(thumbnailRunnable, 1400L)
    }

    private val thumbnailRunnable = Runnable {
        val view = binding.workspaceContainer
        if (!readerActive || !pageLoadedOnce || isFinishing || !hasWindowFocus() ||
            !view.isShown || view.width <= 0 || view.height <= 0 || binding.findInPageCard.isShown ||
            binding.floatingToolbar.isPopoverVisible() || window.decorView.rootView !== view.rootView
        ) return@Runnable
        val pos = IntArray(2)
        view.getLocationInWindow(pos)
        val area = Rect(pos[0], pos[1], pos[0] + view.width, pos[1] + view.height)
        val height = (480f * view.height / view.width).toInt().coerceIn(1, 640)
        val bitmap = Bitmap.createBitmap(480, height, Bitmap.Config.ARGB_8888)
        val library = app.libraryRepository
        val id = inkDoc.docId
        try {
            PixelCopy.request(window, area, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) library.enqueueThumbnail(id, bitmap)
                else bitmap.recycle()
            }, Handler(Looper.getMainLooper()))
        } catch (e: IllegalArgumentException) {
            bitmap.recycle()
        }
    }

    // InkOverlayView.Listener
    override fun onDomStrokesErased(ids: Set<String>) {
        webAnchorBridge.removeDomStrokes(binding.inkWebView, ids)
    }

    override fun onDocumentModified(syncInk: Boolean) {
        refreshLayerButton()
        if (syncInk) scheduleDomInkSync(immediate = true)
        scheduleAutoSave()
    }

    override fun onHistoryChanged(canUndo: Boolean, canRedo: Boolean) {
        binding.floatingToolbar.setUndoRedoEnabled(canUndo, canRedo)
    }

    override fun onRequestDomAnchor(strokeId: String, layerId: String, samplePoints: List<Pair<Float, Float>>) {
        webAnchorBridge.resolveAnchorForStroke(binding.inkWebView, strokeId, layerId, samplePoints)
    }

    override fun onLassoSelectionChanged(hasSelection: Boolean, screenBounds: RectF?) {
        binding.lassoActionBar.visibility = if (hasSelection) View.VISIBLE else View.GONE
        scheduleDomInkSync(immediate = true)
    }

    override fun onEraserTouchedEmptySpace() {
        if (!stylusConfig.autoReturnFromEmptyErase || brushSettings.activeTool != ToolType.ERASER) return
        val targetTool = if (brushSettings.lastPenTool == ToolType.ERASER || brushSettings.lastPenTool == ToolType.LASSO) {
            ToolType.FOUNTAIN_PEN
        } else {
            brushSettings.lastPenTool
        }
        brushSettings = brushSettings.copy(activeTool = targetTool)
        app.preferencesStore.saveBrushSettings(brushSettings)
        binding.inkOverlayView.brushSettings = brushSettings
        binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
        if (stylusConfig.hapticFeedback) {
            binding.workspaceContainer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        showHud("擦到空白处，已切回：${toolLabel(targetTool)}")
    }

    override fun onAnchorResizeStarted(selector: String) {
        val layers = inkDoc.layers
        val owners = layers.asSequence().flatMap { it.strokes.asSequence() }
            .mapNotNull { it.anchor?.selector }.toSet()
        webAnchorBridge.measureBlocksBelow(binding.inkWebView, selector, owners) { blocks ->
            if (!isDestroyed && !isFinishing && inkDoc.layers === layers) {
                binding.inkOverlayView.refineLegacyAnchors(blocks)
                refreshAllDomAnchors()
            }
        }
    }

    override fun onAnchorExpansionChanged(selector: String, extraHeightCss: Float) {
        // setSpacer remeasures the tracked blocks. Commit the full SVG payload
        // once via onDocumentModified on release, not on every drag sample.
        webAnchorBridge.setDomSpacerHeight(binding.inkWebView, selector, extraHeightCss)
    }

    // FloatingInkToolbar.Listener
    override fun onBrushChanged(settings: BrushSettings) {
        brushSettings = settings
        app.preferencesStore.saveBrushSettings(settings)
        binding.inkOverlayView.brushSettings = settings
    }

    override fun onModeChanged(mode: InteractionMode) {
        interactionMode = mode
        binding.workspaceContainer.interactionMode = mode
        if (mode == InteractionMode.BROWSE) {
            binding.floatingToolbar.hidePopover()
        }
    }

    override fun onUndoClicked() {
        binding.inkOverlayView.performUndo()
    }

    override fun onRedoClicked() {
        binding.inkOverlayView.performRedo()
    }

    override fun onToggleVisibilityClicked(visible: Boolean) {
        binding.inkOverlayView.inkVisible = visible
        webAnchorBridge.setDomInkVisible(binding.inkWebView, visible)
    }

    override fun onToggleHighlighterMaskClicked(enabled: Boolean) {
        binding.inkOverlayView.highlighterMaskMode = enabled
        webAnchorBridge.setDomHighlighterMask(binding.inkWebView, enabled)
        showHud(if (enabled) "荧光笔遮罩已开启（背诵模式）" else "荧光笔遮罩已关闭")
    }

    override fun onFindInPageClicked() {
        if (binding.findInPageCard.visibility == View.VISIBLE) {
            closeFindBar()
        } else {
            openFindBar()
        }
    }

    private fun setupFindInPageBar() {
        val adapter = FindResultAdapter { item ->
            webAnchorBridge.jumpToFindMatch(binding.inkWebView, item.index)
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(binding.etFindQuery.windowToken, 0)
        }
        findResultAdapter = adapter
        binding.rvFindResults.layoutManager = LinearLayoutManager(this)
        binding.rvFindResults.adapter = adapter

        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                pendingFindRunnable?.let { uiHandler.removeCallbacks(it) }
                val query = s?.toString()?.trim().orEmpty()
                if (query.isEmpty()) {
                    pendingFindRunnable = null
                    webAnchorBridge.clearFind(binding.inkWebView)
                    updateFindResultsUi(FindSearchResult())
                } else {
                    val task = Runnable {
                        webAnchorBridge.findInDocument(binding.inkWebView, query)
                    }
                    pendingFindRunnable = task
                    uiHandler.postDelayed(task, 160L)
                }
            }
        })
        binding.etFindQuery.setOnEditorActionListener { _, actionId, event ->
            val isEnter = actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isEnter) {
                val query = binding.etFindQuery.text?.toString()?.trim().orEmpty()
                if (query.isNotEmpty()) {
                    if (latestFindResult.query == query && latestFindResult.total > 0) {
                        webAnchorBridge.findNavigate(binding.inkWebView, 1)
                    } else {
                        pendingFindRunnable?.let { uiHandler.removeCallbacks(it) }
                        webAnchorBridge.findInDocument(binding.inkWebView, query)
                    }
                }
                true
            } else {
                false
            }
        }
        binding.btnFindPrev.setOnClickListener {
            if (!binding.etFindQuery.text.isNullOrBlank()) {
                webAnchorBridge.findNavigate(binding.inkWebView, -1)
            }
        }
        binding.btnFindNext.setOnClickListener {
            if (!binding.etFindQuery.text.isNullOrBlank()) {
                webAnchorBridge.findNavigate(binding.inkWebView, 1)
            }
        }
        binding.btnFindToggleList.setOnClickListener {
            findResultsExpanded = !findResultsExpanded
            applyFindResultsListVisibility()
        }
        binding.btnFindClose.setOnClickListener { closeFindBar() }
    }

    private fun updateFindResultsUi(result: FindSearchResult) {
        latestFindResult = result
        binding.tvFindCount.text = if (result.total > 0) {
            val suffix = if (result.capped) "+" else ""
            "${result.activeIndex + 1}/${result.total}$suffix"
        } else {
            "0/0"
        }
        findResultAdapter?.submit(result.items, result.activeIndex)
        if (result.items.isNotEmpty()) {
            val lp = binding.rvFindResults.layoutParams
            val desiredH = if (result.items.size <= 3) {
                ViewGroup.LayoutParams.WRAP_CONTENT
            } else {
                dp(220)
            }
            if (lp.height != desiredH) {
                lp.height = desiredH
                binding.rvFindResults.layoutParams = lp
            }
            val posInList = result.items.indexOfFirst { it.index == result.activeIndex }
            if (posInList >= 0) {
                binding.rvFindResults.scrollToPosition(posInList)
            }
        }
        applyFindResultsListVisibility()
    }

    private fun applyFindResultsListVisibility() {
        val hasItems = latestFindResult.items.isNotEmpty()
        binding.btnFindToggleList.visibility = if (hasItems) View.VISIBLE else View.GONE
        binding.btnFindToggleList.text = if (findResultsExpanded) "▴" else "▾"
        val showList = hasItems && findResultsExpanded && binding.findInPageCard.visibility == View.VISIBLE
        binding.findResultsDivider.visibility = if (showList) View.VISIBLE else View.GONE
        binding.rvFindResults.visibility = if (showList) View.VISIBLE else View.GONE
    }

    private fun openFindBar() {
        binding.findInPageCard.visibility = View.VISIBLE
        binding.floatingToolbar.setFindActive(true)
        findResultsExpanded = true
        binding.etFindQuery.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(binding.etFindQuery, InputMethodManager.SHOW_IMPLICIT)
        val existing = binding.etFindQuery.text?.toString()?.trim().orEmpty()
        if (existing.isNotEmpty()) {
            webAnchorBridge.findInDocument(binding.inkWebView, existing)
        } else {
            applyFindResultsListVisibility()
        }
    }

    private fun closeFindBar() {
        pendingFindRunnable?.let { uiHandler.removeCallbacks(it) }
        pendingFindRunnable = null
        binding.findInPageCard.visibility = View.GONE
        binding.floatingToolbar.setFindActive(false)
        webAnchorBridge.clearFind(binding.inkWebView)
        updateFindResultsUi(FindSearchResult())
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etFindQuery.windowToken, 0)
        binding.etFindQuery.clearFocus()
    }

    private fun confirmClearActiveLayer() {
        val active = inkDoc.activeLayer()
        if (active.strokes.isEmpty()) {
            showHud("当前图层暂无笔迹")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("清空当前图层")
            .setMessage("确定要清空「${active.name}」的 ${active.strokes.size} 条笔迹吗？（可通过撤销恢复）")
            .setPositiveButton("清空") { _, _ ->
                binding.inkOverlayView.clearActiveLayer()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    override fun onRequestCustomColor(currentColor: Int) {
        Dialogs.showColorPickerDialog(this, currentColor) { picked ->
            val updatedQuick = (listOf(picked) + brushSettings.quickColors.filter { it != picked }).take(6)
            brushSettings = when (brushSettings.activeTool) {
                ToolType.HIGHLIGHTER -> brushSettings.copy(highlighterColor = picked, quickColors = updatedQuick)
                ToolType.SHAPE -> brushSettings.copy(shapeColor = picked, quickColors = updatedQuick)
                else -> brushSettings.copy(penColor = picked, quickColors = updatedQuick)
            }
            app.preferencesStore.saveBrushSettings(brushSettings)
            binding.inkOverlayView.brushSettings = brushSettings
            binding.floatingToolbar.setState(brushSettings, interactionMode, binding.inkOverlayView.inkVisible)
        }
    }

    override fun onToolbarPositionChanged(centerXRatio: Float, topYRatio: Float) {
        app.preferencesStore.saveToolbarPosition(centerXRatio, topYRatio)
    }

    override fun onToolbarDragStateChanged(isDragging: Boolean, visualTopPx: Float) {
        if (!isDragging || isToolbarDocked || isImmersive) {
            cancelDockHoldTimer()
            return
        }
        val dockZoneBottom = binding.topBar.bottom - dp(8)
        val nowInZone = visualTopPx <= dockZoneBottom
        if (nowInZone && !isInDockZone) {
            isInDockZone = true
            uiHandler.postDelayed(dockHintRunnable, 220L)
            uiHandler.postDelayed(dockCommitRunnable, 1200L)
        } else if (!nowInZone && isInDockZone) {
            cancelDockHoldTimer()
        }
    }

    override fun onToolbarUndockRequested(fingerRawX: Float, fingerRawY: Float) {
        if (!isToolbarDocked) return
        cancelDockHoldTimer()
        isToolbarDocked = false
        app.preferencesStore.setToolbarDocked(false)
        app.preferencesStore.clearToolbarPosition()
        syncHeaderAndToolbarLayout()
        if (!::stylusConfig.isInitialized || stylusConfig.hapticFeedback) {
            binding.workspaceContainer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        showHud("已分离为悬浮工具栏")
    }

    private class FindResultAdapter(
        private val onClick: (FindMatchItem) -> Unit
    ) : RecyclerView.Adapter<FindResultAdapter.Holder>() {

        private var items: List<FindMatchItem> = emptyList()
        private var activeMatchIndex: Int = -1

        fun submit(newItems: List<FindMatchItem>, activeIndex: Int) {
            items = newItems
            activeMatchIndex = activeIndex
            notifyDataSetChanged()
        }

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val tvSection: TextView = view.findViewById(R.id.tvFindItemSection)
            val tvOrdinal: TextView = view.findViewById(R.id.tvFindItemOrdinal)
            val tvSnippet: TextView = view.findViewById(R.id.tvFindItemSnippet)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_find_result, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val isActive = item.index == activeMatchIndex
            holder.itemView.setBackgroundColor(
                if (isActive) Color.parseColor("#EFF6FF") else Color.TRANSPARENT
            )
            holder.tvSection.text = item.section.ifBlank { "正文" }
            holder.tvOrdinal.text = "#${item.index + 1}"

            val snippet = item.snippet
            if (item.matchStart >= 0 && item.matchLength > 0 && item.matchStart + item.matchLength <= snippet.length) {
                val span = SpannableString(snippet)
                val end = item.matchStart + item.matchLength
                span.setSpan(
                    BackgroundColorSpan(if (isActive) Color.parseColor("#FDBA74") else Color.parseColor("#FEF08A")),
                    item.matchStart,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                span.setSpan(
                    ForegroundColorSpan(Color.parseColor("#0F172A")),
                    item.matchStart,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                span.setSpan(
                    StyleSpan(android.graphics.Typeface.BOLD),
                    item.matchStart,
                    end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                holder.tvSnippet.text = span
            } else {
                holder.tvSnippet.text = snippet
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        const val EXTRA_DOC_ID = "extra_doc_id"

        fun resolveSavedDocScrollYCss(doc: InkDocument): Float {
            if (doc.lastDocScrollYCss.isFinite() && doc.lastDocScrollYCss > 0.5f) {
                return doc.lastDocScrollYCss
            }
            if (doc.lastScrollY > 0 && doc.lastScale.isFinite() && doc.lastScale > 0.1f) {
                return (doc.lastScrollY / doc.lastScale).coerceAtLeast(0f)
            }
            return 0f
        }

        fun resolveSavedCanvasZoom(doc: InkDocument): Float? {
            val z = doc.lastCanvasZoom
            if (!z.isFinite() || z !in 0.25f..3.5f) return null
            val hasExplicitState = z != 1f || doc.lockedLayoutWidthCss > 10f ||
                doc.lastDocScrollYCss > 0.5f ||
                doc.lastActivePanelKey.isNotBlank()
            return if (hasExplicitState) z else null
        }
    }
}
