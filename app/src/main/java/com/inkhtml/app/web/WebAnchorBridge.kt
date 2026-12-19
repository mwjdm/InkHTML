package com.inkhtml.app.web

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.inkhtml.app.ink.InkGeometry
import com.inkhtml.app.ink.AnchorBlock
import com.inkhtml.app.model.AnchorExpansion
import com.inkhtml.app.model.DomAnchor
import com.inkhtml.app.model.FindMatchItem
import com.inkhtml.app.model.FindSearchResult
import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.MeasuredAnchorRect
import com.inkhtml.app.model.ShapeType
import com.inkhtml.app.model.ToolType
import org.json.JSONArray
import org.json.JSONObject

class WebAnchorBridge(
    private val onAnchorResolved: (strokeId: String, layerId: String, anchor: DomAnchor) -> Unit,
    private val onAnchorsMeasured: (Map<String, MeasuredAnchorRect>) -> Unit,
    private val onRouteHashChanged: (hash: String) -> Unit,
    private val onCssViewportWidthMeasured: (cssViewportWidth: Float) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val gson = Gson()

    var onRequestDomRefresh: (() -> Unit)? = null
    var onLayoutScrollChanged: ((layoutScrollX: Float, layoutScrollY: Float) -> Unit)? = null
    var onDomRenderedInkChanged: ((strokeIds: Set<String>, paperSelectors: Set<String>) -> Unit)? = null
    var onFindResultsUpdated: ((FindSearchResult) -> Unit)? = null
    var onReadingStateChanged: ((panelKey: String, docScrollYCss: Float) -> Unit)? = null

    private data class CachedSvgPath(
        val originX: Float,
        val originY: Float,
        val pointCount: Int,
        val width: Float,
        val d: String,
        val isFill: Boolean
    )

    private val svgPathCache = HashMap<String, CachedSvgPath>(256)

    fun installInWebView(webView: WebView) {
        webView.evaluateJavascript(BRIDGE_JS, null)
    }

    fun resolveAnchorForStroke(
        webView: WebView,
        strokeId: String,
        layerId: String,
        samplePoints: List<Pair<Float, Float>>
    ) {
        if (samplePoints.isEmpty()) return
        val safeStroke = JSONObject.quote(strokeId)
        val safeLayer = JSONObject.quote(layerId)
        val ptsArray = JSONArray()
        for ((x, y) in samplePoints) {
            ptsArray.put(JSONArray().apply {
                put(x.toDouble())
                put(y.toDouble())
            })
        }
        val quotedPts = JSONObject.quote(ptsArray.toString())
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.resolveAnchorMulti($safeStroke, $safeLayer, $quotedPts);",
            null
        )
    }

    fun refreshAnchors(webView: WebView, anchors: List<DomAnchor>) {
        refreshAnchorSelectors(webView, anchors.map { it.selector }.distinct())
    }

    fun refreshAnchorSelectors(webView: WebView, selectors: List<String>) {
        val distinct = selectors.distinct()
        val selectorsJson = JSONArray(distinct).toString()
        val quoted = JSONObject.quote(selectorsJson)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.queryAnchors($quoted);",
            null
        )
    }

    internal fun measureBlocksBelow(webView: WebView, selector: String, owners: Set<String>,
                                    callback: (List<AnchorBlock>) -> Unit) {
        if (owners.isEmpty()) return
        val args = "${JSONObject.quote(selector)},${JSONArray(owners)}"
        webView.evaluateJavascript("window.__InkHtmlBridge && window.__InkHtmlBridge.blocksBelow($args)") { raw ->
            val blocks = runCatching { gson.fromJson(raw, Array<AnchorBlock>::class.java) }.getOrNull()
            if (!blocks.isNullOrEmpty()) callback(blocks.toList())
        }
    }

    fun setDomSpacerHeight(webView: WebView, selector: String, extraHeightCss: Float) {
        val quotedSel = JSONObject.quote(selector)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.setSpacer($quotedSel, $extraHeightCss);",
            null
        )
    }

    fun applyAllDomSpacers(webView: WebView, expansions: Map<String, AnchorExpansion>) {
        if (expansions.isEmpty()) return
        val obj = JSONObject()
        for ((sel, exp) in expansions) {
            if (exp.extraHeight > 2f) {
                obj.put(sel, exp.extraHeight.toDouble())
            }
        }
        if (obj.length() == 0) return
        val quoted = JSONObject.quote(obj.toString())
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.applyAllSpacers($quoted);",
            null
        )
    }

    fun applyLockedViewport(
        webView: WebView,
        lockedWidthCss: Float,
        viewWidthDp: Float,
        zoomExtra: Float = 1.0f
    ) {
        if (lockedWidthCss < 200f || viewWidthDp < 100f) return
        val safeExtra = zoomExtra.coerceIn(1.0f, 5.0f)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.applyLockedViewport($lockedWidthCss, $viewWidthDp, $safeExtra);",
            null
        )
    }

    fun setDomHighlighterMask(webView: WebView, enabled: Boolean) {
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.setHighlighterMask($enabled);",
            null
        )
    }

    fun setDomInkVisible(webView: WebView, visible: Boolean) {
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.setInkVisible($visible);",
            null
        )
    }

    fun removeDomStrokes(webView: WebView, ids: Set<String>) {
        for (id in ids) svgPathCache.remove(id)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.removeDomStrokes(${JSONArray(ids)});",
            null
        )
    }

    fun syncDomInk(
        webView: WebView,
        doc: InkDocument,
        inkVisible: Boolean,
        highlighterMask: Boolean,
        selectedStrokeIds: Set<String>,
        nativeStrokeIds: Set<String>,
        pageWidthCss: Float
    ) {
        val groupsObj = JSONObject()
        val groupStrokeArrays = LinkedHashMap<String, JSONArray>()
        val groupExceeds = HashMap<String, Boolean>()
        val boundLimitRight = if (pageWidthCss > 50f) pageWidthCss + 12f else Float.MAX_VALUE

        for (layer in doc.layers) {
            if (!layer.visible) continue
            for (stroke in layer.strokes) {
                if (stroke.id in selectedStrokeIds) continue
                if (stroke.id in nativeStrokeIds) continue
                if (stroke.points.isEmpty()) continue
                val anchor = stroke.anchor
                val selectorKey = if (anchor != null && anchor.selector.isNotBlank()) {
                    anchor.selector
                } else {
                    "__doc_root__"
                }

                // Keep strokes extending into outside-page margins on native overlay so page overflow-x:hidden never clips them
                var isMarginStroke = false
                var exceedsAnchor = false
                val aLeft = anchor?.initialRectLeft ?: 0f
                val aTop = anchor?.initialRectTop ?: 0f
                val aW = anchor?.initialRectWidth ?: 0f
                val aH = anchor?.initialRectHeight ?: 0f
                for (pt in stroke.points) {
                    if (pt.x < -12f || pt.x > boundLimitRight) {
                        isMarginStroke = true
                        break
                    }
                    if (anchor != null) {
                        val lx = pt.x - aLeft
                        val ly = pt.y - aTop
                        if (lx < -2f || ly < -2f || (aW > 1f && lx > aW + 2f) || (aH > 1f && ly > aH + 2f)) {
                            exceedsAnchor = true
                        }
                    }
                }
                if (isMarginStroke) continue

                val cached = svgPathCache[stroke.id]
                val d: String
                val isFill: Boolean
                if (cached != null &&
                    cached.originX == aLeft &&
                    cached.originY == aTop &&
                    cached.pointCount == stroke.points.size &&
                    cached.width == stroke.width
                ) {
                    d = cached.d
                    isFill = cached.isFill
                } else {
                    val built = InkGeometry.buildSvgPathData(stroke, aLeft, aTop)
                    d = built.first
                    isFill = built.second
                    if (d.isNotEmpty()) {
                        svgPathCache[stroke.id] = CachedSvgPath(aLeft, aTop, stroke.points.size, stroke.width, d, isFill)
                    }
                }
                if (d.isEmpty()) continue

                val r = Color.red(stroke.color)
                val g = Color.green(stroke.color)
                val b = Color.blue(stroke.color)
                val cssColor = "rgb($r,$g,$b)"
                val isHl = stroke.tool == ToolType.HIGHLIGHTER
                val alphaVal = if (isHl) stroke.alpha.coerceIn(0.08f, 0.55f) else stroke.alpha.coerceIn(0f, 1f)

                val item = JSONObject().apply {
                    put("id", stroke.id)
                    put("d", d)
                    put("f", isFill)
                    put("c", cssColor)
                    put("a", alphaVal.toDouble())
                    put("w", stroke.width.toDouble())
                    if (isHl) put("hl", true)
                    if (stroke.tool == ToolType.SHAPE && stroke.shapeType == ShapeType.DASHED_LINE) {
                        put("dash", true)
                    }
                }

                val arr = groupStrokeArrays.getOrPut(selectorKey) { JSONArray() }
                arr.put(item)
                if (exceedsAnchor) {
                    groupExceeds[selectorKey] = true
                }
            }
        }

        // Also include selectors that have horizontal or vertical expansion paper even if temporarily empty
        val allSelectors = LinkedHashSet<String>()
        allSelectors.addAll(groupStrokeArrays.keys)
        for ((sel, exp) in doc.anchorExpansions) {
            if (exp.extraWidth > 2f || exp.extraHeight > 2f) allSelectors.add(sel)
        }

        for (sel in allSelectors) {
            val exp = doc.anchorExpansions[sel]
            val arr = groupStrokeArrays[sel] ?: JSONArray()
            val gObj = JSONObject().apply {
                put("s", arr)
                if (groupExceeds[sel] == true) put("ex", true)
                if (exp != null && exp.extraWidth > 2f) put("ew", exp.extraWidth.toDouble())
                if (exp != null && exp.extraHeight > 2f) put("eh", exp.extraHeight.toDouble())
            }
            groupsObj.put(sel, gObj)
        }

        val root = JSONObject().apply {
            put("v", inkVisible)
            put("m", highlighterMask)
            put("g", groupsObj)
        }
        val quoted = JSONObject.quote(root.toString())
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.renderDomInk($quoted);",
            null
        )
    }

    fun captureFullHtml(webView: WebView, callback: (String?) -> Unit) {
        webView.evaluateJavascript(
            "(function(){ return window.__InkHtmlBridge ? window.__InkHtmlBridge.captureHtml() : document.documentElement.outerHTML; })();"
        ) { raw ->
            if (raw == null || raw == "null") {
                callback(null)
            } else {
                val decoded = runCatching { gson.fromJson(raw, String::class.java) }.getOrNull()
                callback(decoded)
            }
        }
    }

    fun findInDocument(webView: WebView, query: String) {
        val quoted = JSONObject.quote(query)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.findInDocument($quoted);",
            null
        )
    }

    fun findNavigate(webView: WebView, delta: Int) {
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.findNavigate($delta);",
            null
        )
    }

    fun jumpToFindMatch(webView: WebView, index: Int) {
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.findJumpTo($index);",
            null
        )
    }

    fun clearFind(webView: WebView) {
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.clearFind();",
            null
        )
    }

    fun restoreActivePanel(webView: WebView, panelKey: String) {
        if (panelKey.isBlank()) return
        val quoted = JSONObject.quote(panelKey)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.restoreActivePanel($quoted);",
            null
        )
    }

    fun scrollToDocYCss(webView: WebView, docYCss: Float) {
        val safeY = docYCss.coerceAtLeast(0f)
        webView.evaluateJavascript(
            "window.__InkHtmlBridge && window.__InkHtmlBridge.scrollToDocY($safeY);",
            null
        )
    }

    @JavascriptInterface
    fun onViewportMetrics(cssViewportWidth: Float) {
        if (cssViewportWidth > 10f) {
            mainHandler.post { onCssViewportWidthMeasured(cssViewportWidth) }
        }
    }

    @JavascriptInterface
    fun onAnchorResolved(
        strokeId: String,
        layerId: String,
        selector: String,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        docX: Float,
        docY: Float,
        isCollapsible: Boolean
    ) {
        if (selector.isBlank()) return
        Log.d(TAG, "Resolved anchor for $strokeId at ($docX,$docY) -> $selector collapsible=$isCollapsible rect=($left,$top,${width}x$height)")
        val anchor = DomAnchor(
            selector = selector,
            offsetX = docX - left,
            offsetY = docY - top,
            initialRectLeft = left,
            initialRectTop = top,
            initialRectWidth = width,
            initialRectHeight = height,
            isCollapsible = isCollapsible
        )
        mainHandler.post {
            onAnchorResolved(strokeId, layerId, anchor)
        }
    }

    @JavascriptInterface
    fun onAnchorsMeasured(jsonPayload: String) {
        val type = object : TypeToken<List<MeasuredAnchorRect>>() {}.type
        val measured = runCatching {
            gson.fromJson<List<MeasuredAnchorRect>>(jsonPayload, type)
        }.getOrNull() ?: return

        val map = HashMap<String, MeasuredAnchorRect>(measured.size)
        for (m in measured) {
            map[m.selector] = m
        }
        mainHandler.post { onAnchorsMeasured(map) }
    }

    @JavascriptInterface
    fun onLayoutScroll(scrollX: Float, scrollY: Float) {
        mainHandler.post {
            onLayoutScrollChanged?.invoke(scrollX, scrollY)
        }
    }

    @JavascriptInterface
    fun onDomLayoutMutated() {
        mainHandler.post {
            onRequestDomRefresh?.invoke()
        }
    }

    @JavascriptInterface
    fun onDomRenderedInk(strokeIdsJson: String, paperSelectorsJson: String) {
        val strokeIds = runCatching {
            val arr = JSONArray(strokeIdsJson)
            HashSet<String>(arr.length()).apply {
                for (i in 0 until arr.length()) add(arr.getString(i))
            }
        }.getOrDefault(emptySet())
        val paperSelectors = runCatching {
            val arr = JSONArray(paperSelectorsJson)
            HashSet<String>(arr.length()).apply {
                for (i in 0 until arr.length()) add(arr.getString(i))
            }
        }.getOrDefault(emptySet())
        mainHandler.post {
            onDomRenderedInkChanged?.invoke(strokeIds, paperSelectors)
        }
    }

    @JavascriptInterface
    fun onHashChanged(hash: String) {
        mainHandler.post { onRouteHashChanged(hash) }
    }

    @JavascriptInterface
    fun onFindResults(jsonPayload: String) {
        val result = parseFindSearchResultJson(jsonPayload)
        mainHandler.post { onFindResultsUpdated?.invoke(result) }
    }

    @JavascriptInterface
    fun onReadingStateChanged(panelKey: String, docScrollYCss: Float) {
        val safeY = if (docScrollYCss.isFinite() && docScrollYCss >= 0f) docScrollYCss else 0f
        mainHandler.post { onReadingStateChanged?.invoke(panelKey, safeY) }
    }

    companion object {
        private const val TAG = "InkAnchor"
        const val JS_INTERFACE_NAME = "InkHtmlAndroid"

        fun parseFindSearchResultJson(jsonPayload: String): FindSearchResult {
            return runCatching {
                val obj = JsonParser.parseString(jsonPayload).asJsonObject
                val itemsArr = obj.getAsJsonArray("items")
                val items = ArrayList<FindMatchItem>(itemsArr?.size() ?: 0)
                if (itemsArr != null) {
                    for (i in 0 until itemsArr.size()) {
                        val el = itemsArr.get(i)
                        if (!el.isJsonObject) continue
                        val it = el.asJsonObject
                        items.add(
                            FindMatchItem(
                                index = if (it.has("index")) it.get("index").asInt else i,
                                section = if (it.has("section") && !it.get("section").isJsonNull) it.get("section").asString else "",
                                snippet = if (it.has("snippet") && !it.get("snippet").isJsonNull) it.get("snippet").asString else "",
                                matchStart = if (it.has("matchStart")) it.get("matchStart").asInt else -1,
                                matchLength = if (it.has("matchLength")) it.get("matchLength").asInt else 0
                            )
                        )
                    }
                }
                FindSearchResult(
                    query = if (obj.has("query") && !obj.get("query").isJsonNull) obj.get("query").asString else "",
                    total = (if (obj.has("total")) obj.get("total").asInt else 0).coerceAtLeast(0),
                    activeIndex = if (obj.has("activeIndex")) obj.get("activeIndex").asInt else -1,
                    capped = if (obj.has("capped")) obj.get("capped").asBoolean else false,
                    items = items
                )
            }.getOrDefault(FindSearchResult())
        }

        val BRIDGE_JS = """
            (function() {
              function reportViewport() {
                try {
                  var w = (window.visualViewport && window.visualViewport.width) ? window.visualViewport.width : window.innerWidth;
                  if (w > 10 && window.InkHtmlAndroid && window.InkHtmlAndroid.onViewportMetrics) {
                    window.InkHtmlAndroid.onViewportMetrics(w);
                  }
                  if (window.InkHtmlAndroid && window.InkHtmlAndroid.onLayoutScroll) {
                    window.InkHtmlAndroid.onLayoutScroll(window.scrollX || 0, window.scrollY || 0);
                  }
                } catch (e) {}
              }
              reportViewport();

              if (window.__InkHtmlBridgeInstalled) {
                if (window.InkHtmlAndroid && window.InkHtmlAndroid.onHashChanged) {
                  window.InkHtmlAndroid.onHashChanged(location.hash || '');
                }
                return;
              }
              window.__InkHtmlBridgeInstalled = true;

              function splitAnchorKey(key) {
                if (!key) return { rawSel: '', contentKey: '' };
                var idx = key.indexOf('@@');
                if (idx < 0) return { rawSel: key, contentKey: '' };
                return { rawSel: key.slice(0, idx), contentKey: key.slice(idx + 2) };
              }

              function fnv1aHex(str) {
                var h = 0x811c9dc5;
                for (var i = 0; i < str.length; i++) {
                  h ^= str.charCodeAt(i);
                  h = Math.imul(h, 0x01000193);
                }
                return 'k_' + (h >>> 0).toString(16);
              }

              function isOnScreen(el) {
                if (!el) return false;
                var r = el.getBoundingClientRect();
                var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                if (vw <= 0 || vh <= 0) return r.width > 0.5 && r.height > 0.5;
                return r.right > 2 && r.bottom > 2 && r.left < vw - 2 && r.top < vh - 2;
              }

              function isDynamicOverlayElement(node) {
                if (!node || node.nodeType !== 1 || isPageWrapper(node)) return false;
                var tag = node.tagName;
                if (tag === 'DIALOG') return true;
                var role = (node.getAttribute('role') || '').toLowerCase();
                if (role === 'dialog' || role === 'alertdialog' || role === 'tooltip') return true;
                if (node.getAttribute('aria-modal') === 'true') return true;
                var cls = (typeof node.className === 'string') ? node.className : '';
                var id = node.id || '';
                var clsId = cls + ' ' + id;
                if (/(popover|popup|modal-card|modal-content|modal-dialog|modal-box|tooltip|dialog|drawer|sidebar|notes-drawer|toast|viewer-overlay|overlay-card)/i.test(clsId)) {
                  if (/(sidebar|drawer|notes-drawer)/i.test(clsId) && !/(popover|popup|modal|tooltip|dialog)/i.test(clsId)) {
                    try {
                      var stSide = window.getComputedStyle(node);
                      var rSide = node.getBoundingClientRect();
                      var vwSide = window.innerWidth || document.documentElement.clientWidth || 9999;
                      return (stSide.position === 'fixed' || stSide.position === 'absolute') && rSide.width < vwSide * 0.92;
                    } catch (e) {
                      return false;
                    }
                  }
                  return true;
                }
                try {
                  var st = window.getComputedStyle(node);
                  if (st.position === 'fixed') {
                    var r = node.getBoundingClientRect();
                    if (r.height >= 60 && r.width < window.innerWidth * 0.96 && !/^(NAV|HEADER|FOOTER)$/i.test(tag)) {
                      return true;
                    }
                  }
                } catch (e) {}
                return false;
              }

              function findDynamicOverlayContainer(el) {
                var cur = el;
                while (cur && cur.nodeType === 1 && cur !== document.body && cur !== document.documentElement) {
                  if (isDynamicOverlayElement(cur)) return cur;
                  cur = cur.parentElement;
                }
                return null;
              }

              function extractOverlayText(el) {
                var clone = el.cloneNode(true);
                if (clone.querySelectorAll) {
                  var sp = clone.querySelectorAll('.inkhtml-dom-spacer');
                  for (var i = 0; i < sp.length; i++) {
                    if (sp[i].parentNode) sp[i].parentNode.removeChild(sp[i]);
                  }
                }
                return (clone.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 160);
              }

              function computeOverlayContentKey(el) {
                if (!el) return '';
                var cls = (typeof el.className === 'string') ? el.className : '';
                var id = el.id || '';
                if (el.tagName === 'ASIDE' || /(sidebar|notes-drawer)/i.test(cls + ' ' + id)) {
                  return '';
                }
                var parts = [];
                var titleEl = el.querySelector && el.querySelector('h1, h2, h3, h4, .tp-title, .modal-title, .modal-head h3, .popover-title, .dialog-title, [data-term], [data-title]');
                if (titleEl && titleEl.textContent) parts.push(titleEl.textContent.trim());
                var attrs = ['data-term', 'data-id', 'data-key', 'data-ch', 'data-slide', 'aria-label'];
                for (var i = 0; i < attrs.length; i++) {
                  var v = el.getAttribute && el.getAttribute(attrs[i]);
                  if (v) parts.push(attrs[i] + '=' + v.trim());
                }
                var img = el.querySelector && el.querySelector('img[src], img[alt]');
                if (img) {
                  var src = img.getAttribute('src') || '';
                  var alt = img.getAttribute('alt') || '';
                  if (src || alt) parts.push(src.slice(-64) + '|' + alt);
                }
                var txt = extractOverlayText(el);
                if (txt) parts.push(txt);
                var raw = parts.join('|');
                return raw ? fnv1aHex(raw) : '';
              }

              function isVisible(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  if (cur.tagName === 'DETAILS' && !cur.open) {
                    var inSummary = el.closest && el.closest('summary');
                    if (!inSummary || !cur.contains(inSummary)) return false;
                  }
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') {
                    return false;
                  }
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r.width > 0.5 && r.height > 0.5;
              }

              function cssEscape(str) {
                if (window.CSS && CSS.escape) return CSS.escape(str);
                return str.replace(/([ #;?%&,.+*~':"!^${'$'}[\]()=>|\/@])/g, '\\${'$'}1');
              }

              function buildSelector(el) {
                if (!el || el.nodeType !== 1) return '';
                if (el.id) return '#' + cssEscape(el.id);
                var dataId = el.getAttribute('data-ink-id');
                if (dataId) return '[data-ink-id="' + dataId.replace(/"/g, '\\"') + '"]';

                var parts = [];
                var cur = el;
                while (cur && cur.nodeType === 1 && cur !== document.documentElement) {
                  if (cur.id) {
                    parts.unshift('#' + cssEscape(cur.id));
                    break;
                  }
                  if (cur === document.body) {
                    parts.unshift('body');
                    break;
                  }
                  var tag = cur.tagName.toLowerCase();
                  var siblingIndex = 1;
                  var sib = cur.previousElementSibling;
                  while (sib) {
                    if (sib.tagName === cur.tagName && !(sib.classList && sib.classList.contains('inkhtml-dom-spacer'))) {
                      siblingIndex++;
                    }
                    sib = sib.previousElementSibling;
                  }
                  parts.unshift(tag + ':nth-of-type(' + siblingIndex + ')');
                  cur = cur.parentElement;
                  if (parts.length >= 24) break;
                }
                return parts.join(' > ');
              }

              function isPageWrapper(node) {
                if (!node || node.nodeType !== 1) return true;
                var tag = node.tagName;
                if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN') return true;
                if (node.matches && node.matches('.container, .panel, [role="tabpanel"], .tab-content')) return true;
                return false;
              }

              // Prefer the smallest meaningful block. Inline markup (links, bold,
              // highlights) must never split the stroke count of one paragraph.
              var localBlocks = 'p,li,dt,dd,pre,blockquote,summary,h1,h2,h3,h4,h5,h6,figcaption';
              function localBlock(el) {
                if (!el) return null;
                var row = el.closest('tr');
                if (row) return row;
                var block = el.closest(localBlocks);
                if (block && !isPageWrapper(block)) return block;
                return null;
              }

              function pickCanonicalAnchor(docX, docY) {
                // Chromium hit tests use layout viewport coordinates, including
                // when pinch zoom has panned within the visual viewport.
                var vx = docX - window.scrollX;
                var vy = docY - window.scrollY;
                var el = document.elementFromPoint(vx, vy);
                if (!el) return null;
                var overlay = findDynamicOverlayContainer(el);
                if (overlay) return overlay;
                var hit = localBlock(el);
                if (hit) return hit;

                // Probe through padding next to a line without crossing into a
                // sibling card. Blank space between lines gets a small tolerance.
                var scope = el.closest('div,section,article,aside,details,main') || el;
                var near = [[0,-5],[0,5],[24,0],[-24,0],[56,0],[-56,0]];
                for (var i = 0; i < near.length; i++) {
                  var candidate = localBlock(document.elementFromPoint(vx + near[i][0], vy + near[i][1]));
                  if (candidate && scope.contains(candidate) && !findDynamicOverlayContainer(candidate)) return candidate;
                }
                var cur = el;
                while (cur && !isPageWrapper(cur)) {
                  if (cur.matches('div,section,article,aside,details,figure,canvas,fieldset,[data-ink-id]') &&
                      getComputedStyle(cur).display !== 'inline') return cur;
                  cur = cur.parentElement;
                }
                return scope;
              }

              // Before inserting paper, locate old section-level ink relative
              // to the original section. Never infer a displacement from the
              // requested spacer height (margins, tables and grids can differ).
              function blocksBelow(sel, owners) {
                var target = document.querySelector(splitAnchorKey(sel).rawSel);
                var out = [];
                if (!target || !isVisible(target) || findDynamicOverlayContainer(target)) return out;
                var boundary = target.getBoundingClientRect().bottom;
                for (var owner = target.parentElement; owner && !isPageWrapper(owner); owner = owner.parentElement) {
                  var key = buildSelector(owner);
                  if (owners.indexOf(key) < 0) continue;
                  var base = owner.getBoundingClientRect();
                  var blocks = owner.querySelectorAll(localBlocks + ',tr,div,aside,figure');
                  for (var i = 0; i < blocks.length; i++) {
                    var b = blocks[i];
                    if (target.contains(b) || isInternalNode(b) || b.closest('tr') && b.tagName !== 'TR') continue;
                    var r = b.getBoundingClientRect();
                    if (r.top < boundary - 0.5 || r.height < 1 || r.width < 1 || !isVisible(b) ||
                        findDynamicOverlayContainer(b) || isFixedInViewport(b)) continue;
                    out.push({ owner:key, selector:buildSelector(b), x:r.left-base.left, y:r.top-base.top,
                               width:r.width, height:r.height, collapsible:isInsideCollapsibleBody(b) });
                  }
                }
                return out;
              }

              function canHoldChildSpacer(el) {
                if (!el || el.nodeType !== 1) return false;
                var t = el.tagName;
                return t === 'DIV' || t === 'DETAILS' || t === 'SECTION' || t === 'ARTICLE' ||
                       t === 'LI' || t === 'BLOCKQUOTE' || t === 'FIELDSET' || t === 'FIGURE' || t === 'FORM';
              }

              function findSpacerFor(el, sel) {
                if (!el) return null;
                if (canHoldChildSpacer(el)) {
                  for (var i = 0; i < el.children.length; i++) {
                    var c = el.children[i];
                    if (c.classList && c.classList.contains('inkhtml-dom-spacer') && c.getAttribute('data-ink-for') === sel) {
                      return { node: c, isChild: true };
                    }
                  }
                }
                var sib = el.nextElementSibling;
                if (sib && sib.classList && sib.classList.contains('inkhtml-dom-spacer') && sib.getAttribute('data-ink-after-for') === sel) {
                  return { node: sib, isChild: false };
                }
                return null;
              }

              function styleSpacerNode(node, extraH) {
                node.style.height = extraH.toFixed(1) + 'px';
                node.style.marginTop = '8px';
                node.style.borderRadius = '10px';
                node.style.border = '1px solid #cbd5e1';
                node.style.backgroundColor = '#f8fafc';
                node.style.backgroundImage = 'radial-gradient(#cbd5e1 1.2px, transparent 1.2px)';
                node.style.backgroundSize = '24px 24px';
                node.style.pointerEvents = 'none';
                node.style.boxSizing = 'border-box';
              }

              function applySpacerInternal(sel, extraH) {
                runInternalDomMutation(function() {
                  var parsed = splitAnchorKey(sel);
                  var el = null;
                  try { el = document.querySelector(parsed.rawSel); } catch (e) {}
                  if (!el || el === document.body || el === document.documentElement) return;
                  if (el.tagName === 'TR') {
                    var cells = el.cells || [];
                    var targetCells = [];
                    for (var ci = 0; ci < cells.length; ci++) {
                      if ((cells[ci].rowSpan || 1) === 1) targetCells.push(cells[ci]);
                    }
                    if (targetCells.length === 0) {
                      for (var ca = 0; ca < cells.length; ca++) targetCells.push(cells[ca]);
                    }
                    if (extraH <= 2) {
                      if (el.hasAttribute('data-ink-extra-h')) el.removeAttribute('data-ink-extra-h');
                      for (var c1 = 0; c1 < targetCells.length; c1++) {
                        var cellReset = targetCells[c1];
                        var origPb = cellReset.getAttribute('data-ink-orig-pb');
                        if (origPb !== null) {
                          if (cellReset.style.paddingBottom !== origPb) cellReset.style.paddingBottom = origPb;
                          cellReset.removeAttribute('data-ink-orig-pb');
                          cellReset.removeAttribute('data-ink-orig-pb-px');
                        }
                        var origVa = cellReset.getAttribute('data-ink-orig-va');
                        if (origVa !== null) {
                          if (cellReset.style.verticalAlign !== origVa) cellReset.style.verticalAlign = origVa;
                          cellReset.removeAttribute('data-ink-orig-va');
                        }
                      }
                    } else {
                      var extraStr = extraH.toFixed(1);
                      if (el.getAttribute('data-ink-extra-h') !== extraStr) {
                        el.setAttribute('data-ink-extra-h', extraStr);
                      }
                      for (var c2 = 0; c2 < targetCells.length; c2++) {
                        var cell = targetCells[c2];
                        var savedPb = cell.getAttribute('data-ink-orig-pb');
                        var basePbPx;
                        if (savedPb === null) {
                          cell.setAttribute('data-ink-orig-pb', cell.style.paddingBottom || '');
                          cell.setAttribute('data-ink-orig-va', cell.style.verticalAlign || '');
                          basePbPx = parseFloat(window.getComputedStyle(cell).paddingBottom) || 8;
                          cell.setAttribute('data-ink-orig-pb-px', String(basePbPx));
                        } else {
                          basePbPx = parseFloat(cell.getAttribute('data-ink-orig-pb-px')) || 8;
                        }
                        if (cell.style.verticalAlign !== 'top') cell.style.verticalAlign = 'top';
                        var targetPb = (basePbPx + extraH).toFixed(1) + 'px';
                        if (cell.style.paddingBottom !== targetPb) cell.style.paddingBottom = targetPb;
                      }
                    }
                    return;
                  }
                  if (el.tagName === 'TD' || el.tagName === 'TH') {
                    var parentTr = el.closest ? el.closest('tr') : null;
                    if (parentTr) {
                      var trSel = buildSelector(parentTr);
                      if (trSel) applySpacerInternal(trSel, extraH);
                    }
                    return;
                  }
                  var existing = findSpacerFor(el, sel);
                  if (extraH <= 2 || isDynamicOverlayElement(el)) {
                    if (existing && existing.node.parentNode) {
                      existing.node.parentNode.removeChild(existing.node);
                    }
                    return;
                  }
                  // A div here shifts later div:nth-of-type anchors.
                  var node = existing ? existing.node : document.createElement('inkhtml-spacer');
                  if (node.className !== 'inkhtml-dom-spacer') node.className = 'inkhtml-dom-spacer';
                  styleSpacerNode(node, extraH);
                  if (!existing) {
                    if (canHoldChildSpacer(el)) {
                      node.setAttribute('data-ink-for', sel);
                      el.appendChild(node);
                    } else if (el.parentNode) {
                      node.setAttribute('data-ink-after-for', sel);
                      el.parentNode.insertBefore(node, el.nextSibling);
                    }
                  }
                  var vis = isVisible(el);
                  if (vis && parsed.contentKey && computeOverlayContentKey(el) !== parsed.contentKey) {
                    vis = false;
                  }
                  var targetDisp = vis ? 'block' : 'none';
                  if (node.style.display !== targetDisp) node.style.display = targetDisp;
                });
              }

              function isInsideCollapsibleBody(el) {
                if (!el || el.nodeType !== 1) return false;
                if (findDynamicOverlayContainer(el)) {
                  return true;
                }
                if (el.tagName === 'DETAILS') {
                  return !!el.open;
                }
                var detailsEl = el.closest ? el.closest('details') : null;
                if (detailsEl && detailsEl.open) {
                  var summaryEl = el.closest('summary');
                  if (!summaryEl || !detailsEl.contains(summaryEl)) {
                    return true;
                  }
                }
                if (el.closest && el.closest('.panel, [role="tabpanel"], .collapse, .accordion-body, [data-collapsible="true"]')) {
                  return true;
                }
                return false;
              }

              function isFixedInViewport(el) {
                var cur = el;
                while (cur && cur.nodeType === 1 && cur !== document.documentElement) {
                  try {
                    if (window.getComputedStyle(cur).position === 'fixed') return true;
                  } catch (e) {}
                  cur = cur.parentElement;
                }
                return false;
              }

              function measureElement(el, sel) {
                var r = el.getBoundingClientRect();
                var isOv = isDynamicOverlayElement(el);
                var baseH = r.height;
                var fullH = r.height;
                var sp = (!isOv && sel) ? findSpacerFor(el, sel) : null;
                if (el.tagName === 'TR') {
                  var trExtra = parseFloat(el.getAttribute('data-ink-extra-h')) || 0;
                  if (trExtra > 2) {
                    baseH = Math.max(20, r.height - trExtra);
                    fullH = r.height;
                  }
                } else if (sp && sp.node && sp.node.style.display !== 'none') {
                  var spRect = sp.node.getBoundingClientRect();
                  var spStyle = window.getComputedStyle(sp.node);
                  var spExtra = spRect.height + (parseFloat(spStyle.marginTop) || 0);
                  if (sp.isChild) {
                    baseH = Math.max(20, r.height - spExtra);
                  } else {
                    fullH = r.height + spExtra;
                  }
                }
                var isFixed = isFixedInViewport(el);
                var layoutSx = window.scrollX || 0;
                var layoutSy = window.scrollY || 0;
                return {
                  left: r.left + layoutSx,
                  top: r.top + layoutSy,
                  width: r.width,
                  height: fullH,
                  baseHeight: baseH,
                  isFixed: isFixed,
                  viewportLeft: r.left,
                  viewportTop: r.top,
                  isOverlay: isOv,
                  measuredVisualLeft: layoutSx,
                  measuredVisualTop: layoutSy
                };
              }

              function collectVisibleOverlays(out, seenKeys) {
                var candidates = document.querySelectorAll('dialog[open], [role="dialog"], [role="alertdialog"], [role="tooltip"], [aria-modal="true"], .term-popover, .popover, .popup, .modal-card, .modal-content, .modal-dialog, .modal-box, .drawer, .notes-drawer, .sidebar, aside, .viewer-overlay');
                for (var i = 0; i < candidates.length; i++) {
                  var el = candidates[i];
                  if (!isVisible(el) || !isOnScreen(el) || !isDynamicOverlayElement(el)) continue;
                  var rawSel = buildSelector(el);
                  if (!rawSel) continue;
                  var ck = computeOverlayContentKey(el);
                  var key = ck ? (rawSel + '@@' + ck) : rawSel;
                  if (seenKeys[key]) continue;
                  seenKeys[key] = true;
                  var m = measureElement(el, key);
                  out.push({
                    selector: key,
                    left: m.left,
                    top: m.top,
                    width: m.width,
                    height: m.height,
                    baseHeight: m.baseHeight,
                    visible: true,
                    isCollapsible: true,
                    isFixed: m.isFixed,
                    viewportLeft: m.viewportLeft,
                    viewportTop: m.viewportTop,
                    isOverlay: true,
                    measuredVisualLeft: m.measuredVisualLeft,
                    measuredVisualTop: m.measuredVisualTop
                  });
                }
              }

              var layoutWidthCss = 0;
              var trackedSelectors = '[]';
              // Panel switches may hide the existing nodes or replace them entirely.
              // Restore layout before measuring any downstream anchor.
              var spacerHeights = new Map();
              function restoreSpacers() {
                spacerHeights.forEach(function(height, key) {
                  var el;
                  try { el = document.querySelector(splitAnchorKey(key).rawSel); } catch (e) { return; }
                  if (!el || !isVisible(el) || isDynamicOverlayElement(el)) return;
                  if (el.tagName === 'TR') {
                    if (el.getAttribute('data-ink-extra-h') !== height.toFixed(1)) applySpacerInternal(key, height);
                    return;
                  }
                  var existing = findSpacerFor(el, key);
                  if (!existing || existing.node.style.display === 'none' ||
                      Math.abs(parseFloat(existing.node.style.height) - height) > 0.1) {
                    applySpacerInternal(key, height);
                  }
                });
              }
              window.__InkHtmlBridge = {
                blocksBelow: blocksBelow,
                applyLockedViewport: function(lockedW, viewWDp, zoomExtra) {
                  try {
                    if (!lockedW || lockedW < 200 || !viewWDp || viewWDp < 100) return;
                    var wInt = Math.round(lockedW);
                    layoutWidthCss = wInt;
                    var fitScale = viewWDp / wInt;
                    var extra = (zoomExtra && zoomExtra > 1.0) ? zoomExtra : 1.0;
                    var targetScale = +(fitScale * extra).toFixed(4);
                    var meta = document.querySelector('meta[name="viewport"]');
                    if (!meta) {
                      meta = document.createElement('meta');
                      meta.name = 'viewport';
                      (document.head || document.documentElement).appendChild(meta);
                    }
                    // The workspace owns pinch gestures. Reopening Chromium's zoom range
                    // changes the layout scroll origin on the next DOM update and loses X.
                    var content = 'width=' + wInt + ', initial-scale=' + targetScale +
                      ', minimum-scale=' + targetScale + ', maximum-scale=' + targetScale + ', user-scalable=yes';
                    if (meta.content !== content) meta.content = content;
                    requestAnimationFrame(function() {
                      reportViewport();
                      notifyMutatedImmediate();
                    });
                  } catch (e) {}
                },
                setSpacer: function(sel, extraH) {
                  try {
                    if (extraH > 2) spacerHeights.set(sel, extraH);
                    else spacerHeights.delete(sel);
                    applySpacerInternal(sel, extraH);
                    syncDomInkOverlaysImmediate();
                    // Read actual reflow in this JS turn, without a round trip
                    // through the Android UI queue for each drag sample.
                    this.queryAnchors(trackedSelectors);
                  } catch (e) {}
                },
                applyAllSpacers: function(mapJson) {
                  try {
                    var map = JSON.parse(mapJson || '{}');
                    Object.keys(map).forEach(function(sel) {
                      if (map[sel] > 2) spacerHeights.set(sel, map[sel]);
                      applySpacerInternal(sel, map[sel]);
                    });
                    notifyMutatedImmediate();
                  } catch (e) {}
                },
                resolveAnchorMulti: function(strokeId, layerId, pointsJson) {
                  try {
                    var pts = JSON.parse(pointsJson);
                    if (!pts || pts.length === 0) return;

                    var pageCssW = layoutWidthCss || document.documentElement.clientWidth || window.innerWidth;
                    var chosen = null;
                    var chosenX = pts[0][0], chosenY = pts[0][1];
                    var allOutsideX = pts.every(function(pt) { return pt[0] < 0 || pt[0] > pageCssW; });
                    if (allOutsideX) {
                      var probeX = Math.min(pageCssW - 24, Math.max(24, chosenX));
                      chosen = pickCanonicalAnchor(probeX, chosenY);
                      while (chosen && chosen !== document.body && isInsideCollapsibleBody(chosen)) {
                        chosen = chosen.parentElement;
                      }
                    } else {
                      var best = -1;
                      var votes = new Map();
                      for (var i = 0; i < pts.length; i++) {
                        var hit = pickCanonicalAnchor(pts[i][0], pts[i][1]);
                        if (!hit) continue;
                        var count = (votes.get(hit) || 0) + 1;
                        votes.set(hit, count);
                        var score = (isDynamicOverlayElement(hit) ? 100 : localBlock(hit) ? 10 : 0) + count;
                        if (score > best) {
                          best = score;
                          chosen = hit;
                          chosenX = pts[i][0];
                          chosenY = pts[i][1];
                        }
                      }
                    }
                    if (!chosen) chosen = document.body;
                    var isCollapsible = isInsideCollapsibleBody(chosen);

                    var sel = buildSelector(chosen);
                    if (!sel) return;
                    if (isDynamicOverlayElement(chosen)) {
                      var ck = computeOverlayContentKey(chosen);
                      if (ck) sel = sel + '@@' + ck;
                      isCollapsible = true;
                    }
                    var m = measureElement(chosen, sel);
                    if (window.InkHtmlAndroid) {
                      window.InkHtmlAndroid.onAnchorResolved(
                        strokeId, layerId, sel, m.left, m.top, m.width, m.height, chosenX, chosenY, isCollapsible
                      );
                    }
                  } catch (e) {}
                },
                queryAnchors: function(selectorsJson) {
                  try {
                    restoreSpacers();
                    trackedSelectors = selectorsJson;
                    var list = JSON.parse(selectorsJson);
                    var out = [];
                    var seenKeys = {};
                    for (var i = 0; i < list.length; i++) {
                      var key = list[i];
                      seenKeys[key] = true;
                      var parsed = splitAnchorKey(key);
                      var el = null;
                      try { el = document.querySelector(parsed.rawSel); } catch (e) {}
                      var vis = !!el && isVisible(el);
                      if (vis && isDynamicOverlayElement(el) && !isOnScreen(el)) {
                        vis = false;
                      }
                      if (vis && parsed.contentKey) {
                        if (computeOverlayContentKey(el) !== parsed.contentKey) {
                          vis = false;
                        }
                      }
                      if (el) {
                        var sp = findSpacerFor(el, key);
                        if (sp && sp.node) {
                          var spDisp = vis ? 'block' : 'none';
                          if (sp.node.style.display !== spDisp) {
                            runInternalDomMutation(function() {
                              sp.node.style.display = spDisp;
                            });
                          }
                        }
                      }
                      if (!vis) {
                        out.push({ selector: key, left: 0, top: 0, width: 0, height: 0, baseHeight: 0, visible: false, isCollapsible: false, isFixed: false, viewportLeft: 0, viewportTop: 0, isOverlay: false, measuredVisualLeft: 0, measuredVisualTop: 0 });
                      } else {
                        var m = measureElement(el, key);
                        out.push({
                          selector: key,
                          left: m.left,
                          top: m.top,
                          width: m.width,
                          height: m.height,
                          baseHeight: m.baseHeight,
                          visible: true,
                          isCollapsible: isInsideCollapsibleBody(el),
                          isFixed: m.isFixed,
                          viewportLeft: m.viewportLeft,
                          viewportTop: m.viewportTop,
                          isOverlay: m.isOverlay,
                          measuredVisualLeft: m.measuredVisualLeft,
                          measuredVisualTop: m.measuredVisualTop
                        });
                      }
                    }
                    collectVisibleOverlays(out, seenKeys);
                    if (window.InkHtmlAndroid) {
                      if (window.InkHtmlAndroid.onLayoutScroll) {
                        window.InkHtmlAndroid.onLayoutScroll(window.scrollX || 0, window.scrollY || 0);
                      }
                      window.InkHtmlAndroid.onAnchorsMeasured(JSON.stringify(out));
                    }
                  } catch (e) {}
                },
                captureHtml: function() {
                  var clone = document.documentElement.cloneNode(true);
                  var findMarks = clone.querySelectorAll('mark.inkhtml-find-hit');
                  for (var fm = 0; fm < findMarks.length; fm++) {
                    var mk = findMarks[fm];
                    if (mk.parentNode) {
                      mk.parentNode.replaceChild(document.createTextNode(mk.textContent || ''), mk);
                    }
                  }
                  var spacers = clone.querySelectorAll('.inkhtml-dom-spacer, .inkhtml-dom-ink-layer, #inkhtml-dom-ink-style, #inkhtml-svg-defs, #inkhtml-find-style');
                  for (var i = 0; i < spacers.length; i++) {
                    if (spacers[i].parentNode) spacers[i].parentNode.removeChild(spacers[i]);
                  }
                  var rels = clone.querySelectorAll('[data-ink-rel]');
                  for (var r = 0; r < rels.length; r++) {
                    rels[r].removeAttribute('data-ink-rel');
                  }
                  var clampedDrops = clone.querySelectorAll('[data-ink-orig-transform]');
                  for (var cd = 0; cd < clampedDrops.length; cd++) {
                    var dropEl = clampedDrops[cd];
                    dropEl.style.transform = dropEl.getAttribute('data-ink-orig-transform') || '';
                    dropEl.removeAttribute('data-ink-orig-transform');
                    if (dropEl.hasAttribute('data-ink-orig-maxw')) {
                      dropEl.style.maxWidth = dropEl.getAttribute('data-ink-orig-maxw') || '';
                      dropEl.removeAttribute('data-ink-orig-maxw');
                    }
                    if (dropEl.hasAttribute('data-ink-orig-maxh')) {
                      dropEl.style.maxHeight = dropEl.getAttribute('data-ink-orig-maxh') || '';
                      dropEl.removeAttribute('data-ink-orig-maxh');
                    }
                  }
                  var trExs = clone.querySelectorAll('[data-ink-extra-h]');
                  for (var t = 0; t < trExs.length; t++) {
                    trExs[t].removeAttribute('data-ink-extra-h');
                  }
                  var tdPbs = clone.querySelectorAll('[data-ink-orig-pb]');
                  for (var d = 0; d < tdPbs.length; d++) {
                    var td = tdPbs[d];
                    td.style.paddingBottom = td.getAttribute('data-ink-orig-pb') || '';
                    if (td.hasAttribute('data-ink-orig-va')) {
                      td.style.verticalAlign = td.getAttribute('data-ink-orig-va') || '';
                    }
                    td.removeAttribute('data-ink-orig-pb');
                    td.removeAttribute('data-ink-orig-pb-px');
                    td.removeAttribute('data-ink-orig-va');
                  }
                  clone.classList.remove('inkhtml-recite-mask', 'inkhtml-ink-hidden');
                  var dt = document.doctype;
                  var doctypeStr = dt ? '<!DOCTYPE ' + dt.name + '>\n' : '<!DOCTYPE html>\n';
                  return doctypeStr + clone.outerHTML;
                },
                setHighlighterMask: function(enabled) {
                  runInternalDomMutation(function() {
                    document.documentElement.classList.toggle('inkhtml-recite-mask', !!enabled);
                  });
                },
                setInkVisible: function(visible) {
                  runInternalDomMutation(function() {
                    document.documentElement.classList.toggle('inkhtml-ink-hidden', !visible);
                  });
                },
                removeDomStrokes: function(ids) {
                  runInternalDomMutation(function() {
                    var keys = Object.keys(domInkMap);
                    for (var i = 0; i < ids.length; i++) {
                      var id = ids[i];
                      delete latestDomRenderedIdSet[id];
                      delete committedDomIdSet[id];
                      for (var k = 0; k < keys.length; k++) {
                        var paths = domInkMap[keys[k]]._inkPathMap;
                        if (!paths || !Object.prototype.hasOwnProperty.call(paths, id)) continue;
                        var path = paths[id];
                        if (path.parentNode) path.parentNode.removeChild(path);
                        delete paths[id];
                      }
                    }
                  });
                },
                renderDomInk: function(payloadJson) {
                  runInternalDomMutation(function() {
                    try {
                      ensureDomInkStyle();
                      var payload = JSON.parse(payloadJson || '{}');
                      document.documentElement.classList.toggle('inkhtml-ink-hidden', payload.v === false);
                      document.documentElement.classList.toggle('inkhtml-recite-mask', !!payload.m);

                      var groups = payload.g || {};
                      var activeKeys = {};
                      var renderedIds = [];
                      var renderedHlMap = {};
                      var renderedPapers = [];
                      var SVG_NS = 'http://www.w3.org/2000/svg';

                      var keys = Object.keys(groups);
                      for (var k = 0; k < keys.length; k++) {
                        var key = keys[k];
                        var grp = groups[key];
                        var isDocRoot = (key === '__doc_root__');
                        var parsed = isDocRoot ? { rawSel: 'body', contentKey: '' } : splitAnchorKey(key);
                        var el = isDocRoot ? document.body : null;
                        if (!isDocRoot) {
                          try { el = document.querySelector(parsed.rawSel); } catch (e) {}
                        }
                        if (!el || !el.isConnected) continue;

                        var host = isDocRoot ? document.body : chooseInkHost(el, grp);
                        if (!host || !host.isConnected) continue;
                        if (host !== document.body && host !== document.documentElement) {
                          var hSt = window.getComputedStyle(host);
                          if (hSt.position === 'static') {
                            host.style.position = 'relative';
                            host.setAttribute('data-ink-rel', '1');
                          }
                        }

                        activeKeys[key] = true;
                        var svg = domInkMap[key];
                        var createdFreshSvg = false;
                        if (!svg || !svg.isConnected || svg.parentElement !== host) {
                          if (svg && svg.parentNode) svg.parentNode.removeChild(svg);
                          svg = document.createElementNS(SVG_NS, 'svg');
                          svg.setAttribute('class', 'inkhtml-dom-ink-layer');
                          svg.setAttribute('data-ink-key', key);
                          var paperGroup = document.createElementNS(SVG_NS, 'g');
                          paperGroup.setAttribute('class', 'inkhtml-paper-group');
                          var strokesGroup = document.createElementNS(SVG_NS, 'g');
                          strokesGroup.setAttribute('class', 'inkhtml-strokes-group');
                          svg.appendChild(paperGroup);
                          svg.appendChild(strokesGroup);
                          svg._inkPaperGroup = paperGroup;
                          svg._inkStrokesGroup = strokesGroup;
                          svg._inkPathMap = {};
                          svg._inkPaperSig = '';
                          host.appendChild(svg);
                          domInkMap[key] = svg;
                          createdFreshSvg = true;
                        }
                        svg._inkPlacement = { ex:grp.ex, ew:grp.ew };
                        svg._inkTargetEl = el;
                        svg._inkHostEl = host;
                        svg._inkContentKey = parsed.contentKey || '';
                        svg._inkIsDocRoot = isDocRoot;
                        positionInkSvg(svg, el, host);

                        // Incremental update for overflow paper rects
                        var extraW = grp.ew || 0;
                        var extraH = grp.eh || 0;
                        var isOv = isDynamicOverlayElement(el);
                        var trExtraH = (el.tagName === 'TR') ? (parseFloat(el.getAttribute('data-ink-extra-h')) || extraH) : 0;
                        var needsPaper = isOv ? (extraW > 2 || extraH > 2) : (extraW > 2 || trExtraH > 2);
                        var paperG = svg._inkPaperGroup;
                        if (needsPaper) {
                          var er = el.getBoundingClientRect();
                          var origW = er.width;
                          var origH = er.height;
                          if (origW > 1 && origH > 1) {
                            var paperSig = trExtraH.toFixed(1) + '|' + extraW.toFixed(1) + '|' + extraH.toFixed(1) + '|' + origW.toFixed(1) + '|' + origH.toFixed(1) + '|' + (isOv ? '1' : '0');
                            if (svg._inkPaperSig !== paperSig) {
                              svg._inkPaperSig = paperSig;
                              while (paperG.firstChild) paperG.removeChild(paperG.firstChild);
                              if (trExtraH > 2) {
                                var rowBaseH = Math.max(20, origH - trExtraH);
                                var paperRow = document.createElementNS(SVG_NS, 'rect');
                                paperRow.setAttribute('x', '0');
                                paperRow.setAttribute('y', rowBaseH.toFixed(1));
                                paperRow.setAttribute('width', origW.toFixed(1));
                                paperRow.setAttribute('height', Math.max(0, origH - rowBaseH).toFixed(1));
                                paperRow.setAttribute('rx', '6');
                                paperRow.setAttribute('fill', 'url(#inkhtml-dot-grid-pat)');
                                paperRow.setAttribute('stroke', '#cbd5e1');
                                paperRow.setAttribute('stroke-width', '1');
                                paperG.appendChild(paperRow);
                              }
                              if (extraW > 2) {
                                var paperR = document.createElementNS(SVG_NS, 'rect');
                                paperR.setAttribute('x', origW.toFixed(1));
                                paperR.setAttribute('y', '0');
                                paperR.setAttribute('width', extraW.toFixed(1));
                                paperR.setAttribute('height', (origH + (isOv ? extraH : 0)).toFixed(1));
                                paperR.setAttribute('rx', '10');
                                paperR.setAttribute('fill', 'url(#inkhtml-dot-grid-pat)');
                                paperR.setAttribute('stroke', '#cbd5e1');
                                paperR.setAttribute('stroke-width', '1');
                                paperG.appendChild(paperR);
                              }
                              if (isOv && extraH > 2) {
                                var paperB = document.createElementNS(SVG_NS, 'rect');
                                paperB.setAttribute('x', '0');
                                paperB.setAttribute('y', origH.toFixed(1));
                                paperB.setAttribute('width', (origW + extraW).toFixed(1));
                                paperB.setAttribute('height', extraH.toFixed(1));
                                paperB.setAttribute('rx', '10');
                                paperB.setAttribute('fill', 'url(#inkhtml-dot-grid-pat)');
                                paperB.setAttribute('stroke', '#cbd5e1');
                                paperB.setAttribute('stroke-width', '1');
                                paperG.appendChild(paperB);
                              }
                            }
                            renderedPapers.push(key);
                          }
                        } else if (svg._inkPaperSig !== '') {
                          svg._inkPaperSig = '';
                          while (paperG.firstChild) paperG.removeChild(paperG.firstChild);
                        }

                        // Incremental Diff for stroke <path> nodes (never destroy unchanged paths!)
                        var strokesG = svg._inkStrokesGroup;
                        var pathMap = svg._inkPathMap || {};
                        var strokes = grp.s || [];
                        var wantedIds = {};
                        for (var wi = 0; wi < strokes.length; wi++) {
                          wantedIds[strokes[wi].id] = true;
                        }
                        var existingIds = Object.keys(pathMap);
                        for (var ei = 0; ei < existingIds.length; ei++) {
                          var oldId = existingIds[ei];
                          if (!wantedIds[oldId]) {
                            var oldPath = pathMap[oldId];
                            if (oldPath && oldPath.parentNode) oldPath.parentNode.removeChild(oldPath);
                            delete pathMap[oldId];
                          }
                        }

                        for (var i = 0; i < strokes.length; i++) {
                          var st = strokes[i];
                          var sig = (st.f ? '1' : '0') + '|' + st.c + '|' + st.a + '|' + st.w + '|' + (st.hl ? '1' : '0') + '|' + (st.dash ? '1' : '0') + '|' + st.d;
                          var p = pathMap[st.id];
                          if (!p || p.parentNode !== strokesG) {
                            p = document.createElementNS(SVG_NS, 'path');
                            p.setAttribute('data-stroke-id', st.id);
                            applyStrokePathAttrs(p, st);
                            p._inkSig = sig;
                            strokesG.appendChild(p);
                            pathMap[st.id] = p;
                          } else if (p._inkSig !== sig) {
                            applyStrokePathAttrs(p, st);
                            p._inkSig = sig;
                          }
                          if (createdFreshSvg && committedDomIdSet[st.id]) {
                            delete committedDomIdSet[st.id];
                          }
                          renderedIds.push(st.id);
                          if (st.hl) renderedHlMap[st.id] = true;
                        }
                        svg._inkPathMap = pathMap;

                        var targetDisp = parsed.contentKey
                          ? ((computeOverlayContentKey(el) === parsed.contentKey) ? '' : 'none')
                          : '';
                        if (svg.style.display !== targetDisp) {
                          svg.style.display = targetDisp;
                        }
                      }

                      // Remove SVGs for keys no longer present
                      var existingKeys = Object.keys(domInkMap);
                      for (var e = 0; e < existingKeys.length; e++) {
                        var ek = existingKeys[e];
                        if (!activeKeys[ek]) {
                          var oldSvg = domInkMap[ek];
                          if (oldSvg && oldSvg.parentNode) oldSvg.parentNode.removeChild(oldSvg);
                          delete domInkMap[ek];
                        }
                      }

                      // Compositor-safe incremental handoff to Android InkOverlayView:
                      // 1) Immediately prune any removed/selected strokes from committedDomIdSet so lasso/erase responds in 0ms.
                      // 2) Keep newly added strokes on InkOverlayView until double-rAF + short compositor settle so Chromium
                      //    definitely swaps the SVG frame to SurfaceFlinger before Android hides the native stroke.
                      var nextRenderedSet = {};
                      var newOpaqueIds = [];
                      var newHlIds = [];
                      for (var ri = 0; ri < renderedIds.length; ri++) {
                        var rid = renderedIds[ri];
                        nextRenderedSet[rid] = true;
                        if (!committedDomIdSet[rid]) {
                          if (renderedHlMap[rid]) {
                            newHlIds.push(rid);
                          } else {
                            newOpaqueIds.push(rid);
                          }
                        }
                      }
                      latestDomRenderedIdSet = nextRenderedSet;
                      latestDomRenderedPapers = renderedPapers;

                      var prunedAny = false;
                      var prevCommittedKeys = Object.keys(committedDomIdSet);
                      for (var pi = 0; pi < prevCommittedKeys.length; pi++) {
                        var pk = prevCommittedKeys[pi];
                        if (!nextRenderedSet[pk]) {
                          delete committedDomIdSet[pk];
                          prunedAny = true;
                        }
                      }
                      var papersKey = renderedPapers.join('|');
                      var papersChanged = (papersKey !== lastReportedPapersKey);
                      lastReportedPapersKey = papersKey;

                      if (prunedAny || papersChanged || (newOpaqueIds.length === 0 && newHlIds.length === 0)) {
                        emitCommittedDomInkToAndroid();
                      }
                      if (newHlIds.length > 0) {
                        scheduleDomInkCommit(newHlIds, 18);
                      }
                      if (newOpaqueIds.length > 0) {
                        scheduleDomInkCommit(newOpaqueIds, 48);
                      }
                    } catch (err) {}
                  });
                },
                findInDocument: function(query) {
                  return fullDocFind(query);
                },
                findNavigate: function(delta) {
                  return fullDocFindNavigate(delta);
                },
                findJumpTo: function(index) {
                  return fullDocFindJumpTo(index);
                },
                clearFind: function() {
                  return fullDocFindClear();
                },
                restoreActivePanel: function(panelKey) {
                  return restoreActivePanelInternal(panelKey);
                },
                scrollToDocY: function(docYCss) {
                  try {
                    window.scrollTo(0, Math.max(0, Number(docYCss) || 0));
                    if (window.InkHtmlAndroid && window.InkHtmlAndroid.onLayoutScroll) {
                      window.InkHtmlAndroid.onLayoutScroll(window.scrollX || 0, window.scrollY || 0);
                    }
                  } catch (e) {}
                }
              };

              var domInkMap = {};
              var latestDomRenderedIdSet = {};
              var committedDomIdSet = {};
              var latestDomRenderedPapers = [];
              var lastReportedPapersKey = '';
              var mo = null;
              var internalDomMutationDepth = 0;
              var clampRafId = null;
              var lastReportedPanelKey = null;

              function isInternalNode(node) {
                var cur = (node && node.nodeType === 1) ? node : (node ? node.parentElement : null);
                while (cur && cur.nodeType === 1) {
                  var id = cur.id || '';
                  if (id === 'inkhtml-svg-defs' || id === 'inkhtml-dom-ink-style' || id === 'inkhtml-find-style') return true;
                  var cl = cur.classList;
                  if (cl && (cl.contains('inkhtml-dom-ink-layer') || cl.contains('inkhtml-dom-spacer') || cl.contains('inkhtml-find-hit'))) {
                    return true;
                  }
                  cur = cur.parentElement;
                }
                return false;
              }

              function hasExternalMutations(records) {
                if (!records || !records.length) return false;
                for (var i = 0; i < records.length; i++) {
                  var rec = records[i];
                  if (rec.type === 'attributes' && rec.attributeName && rec.attributeName.indexOf('data-ink-') === 0) {
                    continue;
                  }
                  if (isInternalNode(rec.target)) continue;
                  return true;
                }
                return false;
              }

              function runInternalDomMutation(fn) {
                var preRecords = (internalDomMutationDepth === 0 && mo) ? mo.takeRecords() : null;
                internalDomMutationDepth++;
                try {
                  return fn();
                } finally {
                  if (internalDomMutationDepth === 1 && mo) {
                    try { mo.takeRecords(); } catch (e) {}
                  }
                  internalDomMutationDepth--;
                  if (internalDomMutationDepth === 0 && preRecords && hasExternalMutations(preRecords)) {
                    setTimeout(notifyMutated, 0);
                  }
                }
              }

              function applyStrokePathAttrs(p, st) {
                p.setAttribute('d', st.d);
                if (st.f) {
                  p.setAttribute('fill', st.c);
                  p.setAttribute('stroke', 'none');
                  p.setAttribute('fill-opacity', String(st.a));
                  p.removeAttribute('stroke-width');
                  p.removeAttribute('stroke-opacity');
                  p.removeAttribute('stroke-linecap');
                  p.removeAttribute('stroke-linejoin');
                  p.removeAttribute('stroke-dasharray');
                } else {
                  p.setAttribute('fill', 'none');
                  p.setAttribute('stroke', st.c);
                  p.setAttribute('stroke-width', String(st.w));
                  p.setAttribute('stroke-opacity', String(st.a));
                  p.setAttribute('stroke-linecap', st.hl ? 'square' : 'round');
                  p.setAttribute('stroke-linejoin', 'round');
                  p.removeAttribute('fill-opacity');
                  if (st.dash) {
                    p.setAttribute('stroke-dasharray', Math.max(4, st.w * 2.5) + ' ' + Math.max(3, st.w * 1.8));
                  } else {
                    p.removeAttribute('stroke-dasharray');
                  }
                }
                if (st.hl) {
                  p.setAttribute('class', 'ink-hl');
                } else {
                  p.removeAttribute('class');
                }
              }

              function emitCommittedDomInkToAndroid() {
                if (!window.InkHtmlAndroid || !window.InkHtmlAndroid.onDomRenderedInk) return;
                window.InkHtmlAndroid.onDomRenderedInk(
                  JSON.stringify(Object.keys(committedDomIdSet)),
                  JSON.stringify(latestDomRenderedPapers)
                );
              }

              function scheduleDomInkCommit(idsToCommit, settleDelayMs) {
                var commitNow = function() {
                  var changed = false;
                  for (var i = 0; i < idsToCommit.length; i++) {
                    var id = idsToCommit[i];
                    if (latestDomRenderedIdSet[id] && !committedDomIdSet[id]) {
                      committedDomIdSet[id] = true;
                      changed = true;
                    }
                  }
                  if (changed) {
                    emitCommittedDomInkToAndroid();
                  }
                };
                if (window.requestAnimationFrame) {
                  requestAnimationFrame(function() {
                    requestAnimationFrame(function() {
                      if (settleDelayMs > 0) {
                        setTimeout(commitNow, settleDelayMs);
                      } else {
                        commitNow();
                      }
                    });
                  });
                } else {
                  setTimeout(commitNow, Math.max(32, settleDelayMs));
                }
              }

              function ensureDomInkStyle() {
                if (!document.getElementById('inkhtml-dom-ink-style')) {
                  var style = document.createElement('style');
                  style.id = 'inkhtml-dom-ink-style';
                  style.textContent =
                    '.inkhtml-dom-ink-layer{position:absolute;width:1px;height:1px;overflow:visible!important;pointer-events:none!important;user-select:none;}' +
                    'html.inkhtml-ink-hidden .inkhtml-dom-ink-layer{display:none!important;}' +
                    '.inkhtml-dom-ink-layer .ink-hl{mix-blend-mode:multiply;}' +
                    'html.inkhtml-recite-mask .inkhtml-dom-ink-layer .ink-hl{stroke-opacity:1!important;fill-opacity:1!important;opacity:1!important;mix-blend-mode:normal!important;}';
                  (document.head || document.documentElement).appendChild(style);
                }
                if (!document.getElementById('inkhtml-svg-defs') && document.body) {
                  var SVG_NS = 'http://www.w3.org/2000/svg';
                  var defsSvg = document.createElementNS(SVG_NS, 'svg');
                  defsSvg.id = 'inkhtml-svg-defs';
                  defsSvg.setAttribute('width', '0');
                  defsSvg.setAttribute('height', '0');
                  defsSvg.style.cssText = 'position:absolute;width:0;height:0;overflow:hidden;pointer-events:none;';
                  var defs = document.createElementNS(SVG_NS, 'defs');
                  var pat = document.createElementNS(SVG_NS, 'pattern');
                  pat.id = 'inkhtml-dot-grid-pat';
                  pat.setAttribute('width', '24');
                  pat.setAttribute('height', '24');
                  pat.setAttribute('patternUnits', 'userSpaceOnUse');
                  var bg = document.createElementNS(SVG_NS, 'rect');
                  bg.setAttribute('width', '24');
                  bg.setAttribute('height', '24');
                  bg.setAttribute('fill', '#f8fafc');
                  var dot = document.createElementNS(SVG_NS, 'circle');
                  dot.setAttribute('cx', '12');
                  dot.setAttribute('cy', '12');
                  dot.setAttribute('r', '1.2');
                  dot.setAttribute('fill', '#cbd5e1');
                  pat.appendChild(bg);
                  pat.appendChild(dot);
                  defs.appendChild(pat);
                  defsSvg.appendChild(defs);
                  document.body.appendChild(defsSvg);
                }
              }

              function ensureFindStyle() {
                if (!document.getElementById('inkhtml-find-style')) {
                  runInternalDomMutation(function() {
                    var style = document.createElement('style');
                    style.id = 'inkhtml-find-style';
                    style.textContent =
                      'mark.inkhtml-find-hit{background:#FEF08A!important;color:#0F172A!important;border-radius:3px;padding:0 1px;-webkit-box-decoration-break:clone;box-decoration-break:clone;}' +
                      'mark.inkhtml-find-hit.inkhtml-find-active{background:#F97316!important;color:#FFFFFF!important;outline:2px solid #EA580C;border-radius:3px;}';
                    (document.head || document.documentElement).appendChild(style);
                  });
                }
              }

              function findNonClippingAncestor(startEl, fallbackEl) {
                var climb = startEl;
                while (climb && climb !== document.documentElement && climb.tagName !== 'DETAILS' && !isDynamicOverlayElement(climb)) {
                  if (climb === document.body) return document.body;
                  try {
                    var cSt = window.getComputedStyle(climb);
                    if (cSt.position === 'fixed') return climb;
                    if (cSt.overflowX === 'visible' && cSt.overflowY === 'visible') {
                      return climb;
                    }
                  } catch (e) {}
                  if (climb.matches && climb.matches('.chapter-panel, [role="tabpanel"], .tab-content')) {
                    return climb;
                  }
                  climb = climb.parentElement;
                }
                return fallbackEl || document.body;
              }

              function chooseInkHost(el, grp) {
                if (!el) return document.body;
                var tag = el.tagName;
                if (tag === 'BODY' || tag === 'HTML') return document.body;
                if (tag === 'DETAILS' || isDynamicOverlayElement(el)) return el;
                if (/^(TR|TD|TH|TBODY|THEAD|TFOOT|TABLE)$/i.test(tag)) {
                  var tbl = (tag === 'TABLE') ? el : (el.closest ? el.closest('table') : null);
                  var hostCand = (tbl && tbl.parentElement) ? tbl.parentElement : document.body;
                  var isHorizScrolled = hostCand && (hostCand.scrollWidth > hostCand.clientWidth + 4);
                  if (grp.ex || (grp.ew && grp.ew > 2) || !isHorizScrolled) {
                    return findNonClippingAncestor(hostCand, hostCand || document.body);
                  }
                  return hostCand || document.body;
                }
                try {
                  var st = window.getComputedStyle(el);
                  var clips = (st.overflowX && st.overflowX !== 'visible') || (st.overflowY && st.overflowY !== 'visible');
                  if (clips && (grp.ex || (grp.ew && grp.ew > 2))) {
                    return findNonClippingAncestor(el.parentElement, el);
                  }
                } catch (e) {}
                return el;
              }

              function scheduleClampDropdowns() {
                if (clampRafId !== null) return;
                var run = function() {
                  clampRafId = null;
                  clampVisibleDropdownsToViewport();
                };
                if (window.requestAnimationFrame) {
                  clampRafId = requestAnimationFrame(run);
                } else {
                  clampRafId = setTimeout(run, 16);
                }
              }

              function clampVisibleDropdownsToViewport() {
                runInternalDomMutation(function() {
                  try {
                    var vw = Math.min(window.innerWidth || 99999, document.documentElement.clientWidth || 99999);
                    var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                    if (!vw || vw < 150 || vw > 99990) return;
                    var margin = 8;
                    var maxW = Math.max(180, Math.floor(vw - margin * 2));
                    var list = document.querySelectorAll('.search-dropdown, [role="listbox"], .dropdown-menu, [class*="search-result"], [class*="autocomplete"]');
                    for (var i = 0; i < list.length; i++) {
                      var el = list[i];
                      if (!isVisible(el)) {
                        if (el._inkClampApplied) {
                          var resetT = el.getAttribute('data-ink-orig-transform');
                          if (resetT !== null && el.style.transform !== resetT) {
                            el.style.transform = resetT;
                          }
                          el._inkClampDx = 0;
                          el._inkClampApplied = false;
                        }
                        continue;
                      }
                      var origT = el.getAttribute('data-ink-orig-transform');
                      if (origT === null) {
                        origT = el.style.transform || '';
                        el.setAttribute('data-ink-orig-transform', origT);
                      }
                      var r = el.getBoundingClientRect();
                      var desiredMaxW = maxW + 'px';
                      if (r.width > maxW + 0.5 && el.style.maxWidth !== desiredMaxW) {
                        if (!el.hasAttribute('data-ink-orig-maxw')) {
                          el.setAttribute('data-ink-orig-maxw', el.style.maxWidth || '');
                        }
                        el.style.maxWidth = desiredMaxW;
                        r = el.getBoundingClientRect();
                      }
                      if (vh > 240 && r.top >= 0 && r.bottom > vh - margin) {
                        var availH = Math.max(160, Math.floor(vh - r.top - 12));
                        var desiredMaxH = availH + 'px';
                        if (el.style.maxHeight !== desiredMaxH) {
                          if (!el.hasAttribute('data-ink-orig-maxh')) {
                            el.setAttribute('data-ink-orig-maxh', el.style.maxHeight || '');
                          }
                          el.style.maxHeight = desiredMaxH;
                        }
                      }
                      var prevDx = el._inkClampApplied ? (el._inkClampDx || 0) : 0;
                      var baseLeft = r.left - prevDx;
                      var baseRight = r.right - prevDx;
                      var dx = 0;
                      if (baseRight > vw - margin) {
                        dx = (vw - margin) - baseRight;
                      }
                      if (baseLeft + dx < margin) {
                        dx += margin - (baseLeft + dx);
                      }
                      var roundedDx = Math.abs(dx) > 0.5 ? (Math.round(dx * 2) / 2) : 0;
                      var targetTransform = roundedDx !== 0
                        ? ((origT ? (origT + ' ') : '') + 'translateX(' + roundedDx + 'px)')
                        : origT;
                      if (el.style.transform !== targetTransform) {
                        el.style.transform = targetTransform;
                      }
                      el._inkClampDx = roundedDx;
                      el._inkClampApplied = (roundedDx !== 0);
                    }
                  } catch (e) {}
                });
              }

              function setStyleIfChanged(el, prop, val) {
                if (el.style[prop] !== val) {
                  el.style[prop] = val;
                }
              }

              function positionInkSvg(svg, el, host) {
                try {
                  if (svg._inkIsDocRoot) {
                    var bStRoot = window.getComputedStyle(document.body);
                    if (bStRoot.position === 'static') {
                      setStyleIfChanged(svg, 'left', '0px');
                      setStyleIfChanged(svg, 'top', '0px');
                    } else {
                      var bRect = document.body.getBoundingClientRect();
                      var bbL = parseFloat(bStRoot.borderLeftWidth) || 0;
                      var bbT = parseFloat(bStRoot.borderTopWidth) || 0;
                      setStyleIfChanged(svg, 'left', (-(bRect.left + window.scrollX) - bbL) + 'px');
                      setStyleIfChanged(svg, 'top', (-(bRect.top + window.scrollY) - bbT) + 'px');
                    }
                    return;
                  }
                  var elRect = el.getBoundingClientRect();
                  if (host === document.body) {
                    var bSt = window.getComputedStyle(document.body);
                    if (bSt.position === 'static') {
                      setStyleIfChanged(svg, 'left', (elRect.left + window.scrollX) + 'px');
                      setStyleIfChanged(svg, 'top', (elRect.top + window.scrollY) + 'px');
                      return;
                    }
                  }
                  var hostRect = host.getBoundingClientRect();
                  var hSt = window.getComputedStyle(host);
                  var bL = parseFloat(hSt.borderLeftWidth) || 0;
                  var bT = parseFloat(hSt.borderTopWidth) || 0;
                  var hScrollL = host.scrollLeft || 0;
                  var hScrollT = host.scrollTop || 0;
                  setStyleIfChanged(svg, 'left', (elRect.left - hostRect.left - bL + hScrollL) + 'px');
                  setStyleIfChanged(svg, 'top', (elRect.top - hostRect.top - bT + hScrollT) + 'px');
                } catch (e) {}
              }

              function syncDomInkOverlaysImmediate() {
                scheduleClampDropdowns();
                restoreSpacers();
                runInternalDomMutation(function() {
                  var keys = Object.keys(domInkMap);
                  for (var i = 0; i < keys.length; i++) {
                    var svg = domInkMap[keys[i]];
                    if (!svg) continue;
                    var el = svg._inkTargetEl;
                    var host = svg._inkHostEl;
                    if (!svg.isConnected || !el || !el.isConnected) {
                      if (svg.isConnected) svg.remove();
                      try {
                        el = svg._inkIsDocRoot ? document.body : document.querySelector(splitAnchorKey(keys[i]).rawSel);
                      } catch (e) { continue; }
                      if (!el || !isVisible(el)) continue;
                      host = chooseInkHost(el, svg._inkPlacement);
                      if (!host || !host.isConnected) continue;
                      if (host !== document.body && host !== document.documentElement &&
                          getComputedStyle(host).position === 'static') {
                        host.style.position = 'relative';
                        host.setAttribute('data-ink-rel', '1');
                      }
                      host.appendChild(svg);
                      svg._inkTargetEl = el;
                      svg._inkHostEl = host;
                      positionInkSvg(svg, el, host);
                    }
                    if (svg._inkContentKey) {
                      var wantDisp = (computeOverlayContentKey(el) === svg._inkContentKey) ? '' : 'none';
                      setStyleIfChanged(svg, 'display', wantDisp);
                    }
                    if (host && (host !== el || host === document.body)) {
                      positionInkSvg(svg, el, host);
                    }
                  }
                });
              }

              // ---- Full-Document Cross-Chapter Search & Active Panel Helpers ----
              var PANEL_SELECTOR = '.chapter-panel, .panel, [role="tabpanel"], .tab-pane, .slide, [data-tab-panel], [data-panel]';
              var findState = { query: '', matches: [], activeIndex: -1, capped: false, activeHighlights: [], activeMarkEl: null };

              function findEnclosingPanel(el) {
                var cur = el;
                while (cur && cur.nodeType === 1 && cur !== document.body && cur !== document.documentElement) {
                  if (cur.matches && cur.matches(PANEL_SELECTOR)) {
                    return cur;
                  }
                  cur = cur.parentElement;
                }
                return null;
              }

              function extractPanelTitle(panel) {
                if (!panel) return '';
                if (panel.dataset && panel.dataset.ch) {
                  var navBtn = document.querySelector('.nav-ch-btn[data-ch="' + panel.dataset.ch + '"]');
                  if (navBtn) {
                    var numEl = navBtn.querySelector('.nav-ch-num');
                    var titleEl = navBtn.querySelector('.nav-ch-title');
                    if (numEl && titleEl) {
                      return '第' + numEl.textContent.trim() + '章 ' + titleEl.textContent.trim();
                    }
                    var navTxt = (navBtn.textContent || '').replace(/\s+/g, ' ').trim();
                    if (navTxt) return navTxt.slice(0, 32);
                  }
                  return '第 ' + panel.dataset.ch + ' 章';
                }
                if (panel.id) {
                  var safeId = cssEscape(panel.id);
                  var tabBtn = document.querySelector('[aria-controls="' + safeId + '"], [data-target="#' + safeId + '"], [data-bs-target="#' + safeId + '"], a[href="#' + safeId + '"]');
                  if (!tabBtn) {
                    var btns = document.querySelectorAll('button[onclick], .tab-btn[onclick], [role="tab"]');
                    for (var bi = 0; bi < btns.length; bi++) {
                      var oc = btns[bi].getAttribute('onclick') || '';
                      if (oc.indexOf("'" + panel.id + "'") >= 0 || oc.indexOf('"' + panel.id + '"') >= 0) {
                        tabBtn = btns[bi];
                        break;
                      }
                    }
                  }
                  if (tabBtn) {
                    var tTxt = (tabBtn.textContent || '').replace(/\s+/g, ' ').trim();
                    if (tTxt) return tTxt.slice(0, 32);
                  }
                }
                var heading = panel.querySelector && panel.querySelector('h1, h2, h3, .chapter-title, .panel-title');
                if (heading && heading.textContent) {
                  return heading.textContent.replace(/\s+/g, ' ').trim().slice(0, 32);
                }
                return '';
              }

              function activatePanelElement(panel) {
                if (!panel) return false;
                if (panel.dataset && panel.dataset.ch) {
                  var chRaw = panel.dataset.ch;
                  var chVal = isNaN(Number(chRaw)) ? chRaw : Number(chRaw);
                  if (typeof window.switchChapter === 'function') {
                    try {
                      window.switchChapter(chVal, '__ink_no_scroll__');
                      if (isVisible(panel)) return true;
                    } catch (e) {}
                  }
                  var navBtn = document.querySelector('.nav-ch-btn[data-ch="' + chRaw + '"]');
                  if (navBtn) {
                    try { navBtn.click(); } catch (e) {}
                    if (isVisible(panel)) return true;
                  }
                }
                if (panel.id) {
                  var safeId = cssEscape(panel.id);
                  var tabBtn = document.querySelector('[aria-controls="' + safeId + '"], [data-target="#' + safeId + '"], [data-bs-target="#' + safeId + '"], a[href="#' + safeId + '"]');
                  if (!tabBtn) {
                    var btns = document.querySelectorAll('button[onclick], .tab-btn[onclick], [role="tab"]');
                    for (var i = 0; i < btns.length; i++) {
                      var oc = btns[i].getAttribute('onclick') || '';
                      if (oc.indexOf("'" + panel.id + "'") >= 0 || oc.indexOf('"' + panel.id + '"') >= 0) {
                        tabBtn = btns[i];
                        break;
                      }
                    }
                  }
                  if (tabBtn) {
                    try { tabBtn.click(); } catch (e) {}
                    if (isVisible(panel)) return true;
                  }
                }
                if (panel.hasAttribute('hidden')) panel.removeAttribute('hidden');
                if (panel.parentElement) {
                  var sibs = panel.parentElement.children;
                  for (var s = 0; s < sibs.length; s++) {
                    if (sibs[s] !== panel && sibs[s].matches && sibs[s].matches(PANEL_SELECTOR)) {
                      sibs[s].classList.remove('active', 'show');
                    }
                  }
                }
                panel.classList.add('active');
                if (window.getComputedStyle(panel).display === 'none') {
                  panel.style.display = 'block';
                }
                return true;
              }

              function revealElementAncestors(targetEl) {
                if (!targetEl) return false;
                var changed = false;
                var chain = [];
                var cur = targetEl.nodeType === 1 ? targetEl : targetEl.parentElement;
                while (cur && cur.nodeType === 1 && cur !== document.body && cur !== document.documentElement) {
                  chain.push(cur);
                  cur = cur.parentElement;
                }
                for (var i = chain.length - 1; i >= 0; i--) {
                  var node = chain[i];
                  if (node.tagName === 'DETAILS' && !node.open) {
                    node.open = true;
                    changed = true;
                  }
                  if (node.matches && node.matches(PANEL_SELECTOR) && !isVisible(node)) {
                    activatePanelElement(node);
                    changed = true;
                  } else if (node.hasAttribute && node.hasAttribute('hidden')) {
                    node.removeAttribute('hidden');
                    changed = true;
                  } else {
                    try {
                      if (window.getComputedStyle(node).display === 'none') {
                        if (node.matches && node.matches('.collapse, .accordion-body, .accordion-collapse')) {
                          node.classList.add('show', 'open', 'active');
                          if (window.getComputedStyle(node).display === 'none') node.style.display = 'block';
                          changed = true;
                        }
                      }
                    } catch (e) {}
                  }
                }
                return changed;
              }

              function clearFindHighlightsOnly() {
                if (!findState.activeHighlights.length) {
                  findState.activeMarkEl = null;
                  return;
                }
                runInternalDomMutation(function() {
                  for (var i = findState.activeHighlights.length - 1; i >= 0; i--) {
                    var entry = findState.activeHighlights[i];
                    try {
                      var reps = entry.replacements;
                      var anchorNode = null;
                      for (var j = 0; j < reps.length; j++) {
                        if (reps[j] && reps[j].parentNode) {
                          anchorNode = reps[j];
                          break;
                        }
                      }
                      if (anchorNode && anchorNode.parentNode) {
                        anchorNode.parentNode.insertBefore(entry.origNode, anchorNode);
                      }
                      for (var k = 0; k < reps.length; k++) {
                        if (reps[k] && reps[k].parentNode) {
                          reps[k].parentNode.removeChild(reps[k]);
                        }
                      }
                    } catch (e) {}
                  }
                  findState.activeHighlights = [];
                  findState.activeMarkEl = null;
                });
              }

              function isSkippedFindAncestor(el) {
                var cur = el;
                while (cur && cur.nodeType === 1 && cur !== document.body) {
                  var tag = cur.tagName;
                  if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'NOSCRIPT' || tag === 'TEMPLATE' ||
                      tag === 'SVG' || tag === 'TEXTAREA' || tag === 'INPUT' || tag === 'SELECT' || tag === 'OPTION') {
                    return true;
                  }
                  var id = cur.id || '';
                  if (id === 'searchDropdown' || id === 'inkhtml-svg-defs' || id === 'inkhtml-dom-ink-style' || id === 'inkhtml-find-style') {
                    return true;
                  }
                  var cl = cur.classList;
                  if (cl && (cl.contains('inkhtml-dom-ink-layer') || cl.contains('inkhtml-dom-spacer') || cl.contains('search-dropdown'))) {
                    return true;
                  }
                  cur = cur.parentElement;
                }
                return false;
              }

              function buildFindSnippet(fullText, start, len) {
                var ctxBefore = 16;
                var ctxAfter = 24;
                var s = Math.max(0, start - ctxBefore);
                var e = Math.min(fullText.length, start + len + ctxAfter);
                var rawPrefix = fullText.slice(s, start).replace(/\s+/g, ' ');
                var rawMatch = fullText.slice(start, start + len).replace(/\s+/g, ' ');
                var rawSuffix = fullText.slice(start + len, e).replace(/\s+/g, ' ');
                var leadEllipsis = s > 0 ? '…' : '';
                var trailEllipsis = e < fullText.length ? '…' : '';
                var snippet = leadEllipsis + rawPrefix + rawMatch + rawSuffix + trailEllipsis;
                var matchStart = leadEllipsis.length + rawPrefix.length;
                return { snippet: snippet, matchStart: matchStart, matchLength: rawMatch.length };
              }

              function sendFindResultsToAndroid() {
                if (!window.InkHtmlAndroid || !window.InkHtmlAndroid.onFindResults) return;
                var total = findState.matches.length;
                var maxItems = 200;
                var startIdx = 0;
                if (total > maxItems && findState.activeIndex >= maxItems - 20) {
                  startIdx = Math.min(total - maxItems, Math.max(0, findState.activeIndex - 60));
                }
                var endIdx = Math.min(total, startIdx + maxItems);
                var preview = [];
                for (var i = startIdx; i < endIdx; i++) {
                  var m = findState.matches[i];
                  preview.push({
                    index: i,
                    section: m.section,
                    snippet: m.snippet,
                    matchStart: m.matchStart,
                    matchLength: m.matchLength
                  });
                }
                window.InkHtmlAndroid.onFindResults(JSON.stringify({
                  query: findState.query,
                  total: total,
                  activeIndex: findState.activeIndex,
                  capped: findState.capped,
                  items: preview
                }));
              }

              function applyHighlightsForActiveMatch(targetIndex) {
                clearFindHighlightsOnly();
                var total = findState.matches.length;
                if (total === 0 || targetIndex < 0 || targetIndex >= total) {
                  findState.activeIndex = -1;
                  sendFindResultsToAndroid();
                  return;
                }
                findState.activeIndex = targetIndex;
                var activeMatch = findState.matches[targetIndex];
                var targetEl = activeMatch.node && activeMatch.node.parentElement;
                var didSwitch = revealElementAncestors(targetEl);
                ensureFindStyle();

                var activePanel = activeMatch.panelEl;
                var groupedByNode = [];
                var nodeMap = (typeof Map === 'function') ? new Map() : null;
                var highlightedCount = 0;
                var MAX_MARKS = 320;

                function addMatchToNodeGroup(idx, m) {
                  if (!m.node || !m.node.parentNode) return;
                  var list = null;
                  if (nodeMap) {
                    list = nodeMap.get(m.node);
                    if (!list) {
                      list = [];
                      nodeMap.set(m.node, list);
                      groupedByNode.push({ node: m.node, items: list });
                    }
                  } else {
                    for (var gi = 0; gi < groupedByNode.length; gi++) {
                      if (groupedByNode[gi].node === m.node) { list = groupedByNode[gi].items; break; }
                    }
                    if (!list) {
                      list = [];
                      groupedByNode.push({ node: m.node, items: list });
                    }
                  }
                  list.push({ idx: idx, start: m.start, end: m.end });
                  highlightedCount++;
                }

                // Always include active match plus matches in the same panel (up to MAX_MARKS)
                addMatchToNodeGroup(targetIndex, activeMatch);
                for (var i = 0; i < total && highlightedCount < MAX_MARKS; i++) {
                  if (i === targetIndex) continue;
                  var m = findState.matches[i];
                  if (m.panelEl === activePanel) {
                    addMatchToNodeGroup(i, m);
                  }
                }

                var activeMarkEl = null;
                runInternalDomMutation(function() {
                  for (var g = 0; g < groupedByNode.length; g++) {
                    var grp = groupedByNode[g];
                    var origNode = grp.node;
                    var parent = origNode.parentNode;
                    if (!parent) continue;
                    grp.items.sort(function(a, b) { return a.start - b.start; });
                    var text = origNode.nodeValue || '';
                    var cursor = 0;
                    var reps = [];
                    var frag = document.createDocumentFragment();
                    for (var k = 0; k < grp.items.length; k++) {
                      var it = grp.items[k];
                      if (it.start < cursor || it.end > text.length) continue;
                      if (it.start > cursor) {
                        var beforeTxt = document.createTextNode(text.slice(cursor, it.start));
                        reps.push(beforeTxt);
                        frag.appendChild(beforeTxt);
                      }
                      var mk = document.createElement('mark');
                      mk.className = (it.idx === targetIndex) ? 'inkhtml-find-hit inkhtml-find-active' : 'inkhtml-find-hit';
                      mk.setAttribute('data-ink-find-idx', String(it.idx));
                      mk.textContent = text.slice(it.start, it.end);
                      if (it.idx === targetIndex) activeMarkEl = mk;
                      reps.push(mk);
                      frag.appendChild(mk);
                      cursor = it.end;
                    }
                    if (cursor < text.length) {
                      var afterTxt = document.createTextNode(text.slice(cursor));
                      reps.push(afterTxt);
                      frag.appendChild(afterTxt);
                    }
                    parent.insertBefore(frag, origNode);
                    parent.removeChild(origNode);
                    findState.activeHighlights.push({ origNode: origNode, replacements: reps });
                  }
                });
                findState.activeMarkEl = activeMarkEl;

                var scrollToActive = function() {
                  try {
                    if (findState.activeMarkEl && findState.activeMarkEl.isConnected) {
                      var r = findState.activeMarkEl.getBoundingClientRect();
                      var vh = window.innerHeight || document.documentElement.clientHeight || 600;
                      var targetY = Math.max(0, (window.scrollY || 0) + r.top - vh * 0.42);
                      window.scrollTo({ top: targetY, behavior: 'smooth' });
                    }
                  } catch (e) {}
                };
                if (window.requestAnimationFrame) {
                  requestAnimationFrame(function() {
                    scrollToActive();
                    if (didSwitch) setTimeout(scrollToActive, 90);
                  });
                } else {
                  setTimeout(scrollToActive, 40);
                }

                if (didSwitch) {
                  setTimeout(notifyMutatedImmediate, 100);
                  setTimeout(notifyMutatedImmediate, 320);
                  reportReadingStateIfChanged(true);
                }
                sendFindResultsToAndroid();
              }

              function fullDocFind(query) {
                clearFindHighlightsOnly();
                var q = (query || '').trim();
                if (!q || !document.body) {
                  findState = { query: '', matches: [], activeIndex: -1, capped: false, activeHighlights: [], activeMarkEl: null };
                  sendFindResultsToAndroid();
                  return;
                }
                var qLower = q.toLowerCase();
                var qLen = qLower.length;
                var MAX_MATCHES = 1000;
                var matches = [];
                var capped = false;
                var panelTitleCache = (typeof WeakMap === 'function') ? new WeakMap() : null;

                var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null, false);
                var node;
                while ((node = walker.nextNode())) {
                  var rawVal = node.nodeValue;
                  if (!rawVal || rawVal.length < qLen) continue;
                  var lowerVal = rawVal.toLowerCase();
                  var firstHit = lowerVal.indexOf(qLower);
                  if (firstHit < 0) continue;
                  var parentEl = node.parentElement;
                  if (!parentEl || isSkippedFindAncestor(parentEl)) continue;

                  var panel = findEnclosingPanel(parentEl);
                  var sectionTitle = '';
                  if (panel) {
                    if (panelTitleCache && panelTitleCache.has(panel)) {
                      sectionTitle = panelTitleCache.get(panel);
                    } else {
                      sectionTitle = extractPanelTitle(panel) || '正文';
                      if (panelTitleCache) panelTitleCache.set(panel, sectionTitle);
                    }
                  } else {
                    sectionTitle = '当前页';
                  }

                  var pos = firstHit;
                  while (pos >= 0) {
                    var sn = buildFindSnippet(rawVal, pos, qLen);
                    matches.push({
                      node: node,
                      start: pos,
                      end: pos + qLen,
                      panelEl: panel,
                      section: sectionTitle,
                      snippet: sn.snippet,
                      matchStart: sn.matchStart,
                      matchLength: sn.matchLength
                    });
                    if (matches.length >= MAX_MATCHES) {
                      capped = true;
                      break;
                    }
                    pos = lowerVal.indexOf(qLower, pos + qLen);
                  }
                  if (capped) break;
                }

                findState = {
                  query: q,
                  matches: matches,
                  activeIndex: -1,
                  capped: capped,
                  activeHighlights: [],
                  activeMarkEl: null
                };
                if (matches.length === 0) {
                  sendFindResultsToAndroid();
                  return;
                }
                // Prefer starting at the first match in the currently visible panel if available
                var startIndex = 0;
                for (var mi = 0; mi < matches.length; mi++) {
                  var mp = matches[mi].panelEl;
                  if (!mp || isVisible(mp)) {
                    startIndex = mi;
                    break;
                  }
                }
                applyHighlightsForActiveMatch(startIndex);
              }

              function fullDocFindNavigate(delta) {
                var total = findState.matches.length;
                if (total === 0) return;
                var step = Number(delta) || 1;
                var next = ((findState.activeIndex < 0 ? 0 : findState.activeIndex + step) % total + total) % total;
                applyHighlightsForActiveMatch(next);
              }

              function fullDocFindJumpTo(index) {
                var total = findState.matches.length;
                var idx = Number(index);
                if (total === 0 || isNaN(idx) || idx < 0 || idx >= total) return;
                applyHighlightsForActiveMatch(idx);
              }

              function fullDocFindClear() {
                clearFindHighlightsOnly();
                findState = { query: '', matches: [], activeIndex: -1, capped: false, activeHighlights: [], activeMarkEl: null };
                sendFindResultsToAndroid();
              }

              function detectActivePanelKey() {
                try {
                  var info = {};
                  var activeCh = document.querySelector('.chapter-panel.active');
                  if (activeCh) {
                    if (activeCh.dataset && activeCh.dataset.ch) info.ch = String(activeCh.dataset.ch);
                    if (activeCh.id) info.panelId = activeCh.id;
                  } else {
                    var activePanel = document.querySelector('.panel.active, [role="tabpanel"].active, .tab-pane.active, .tab-content > .active');
                    if (!activePanel) {
                      var tps = document.querySelectorAll('[role="tabpanel"]');
                      for (var i = 0; i < tps.length; i++) {
                        if (isVisible(tps[i])) { activePanel = tps[i]; break; }
                      }
                    }
                    if (activePanel) {
                      if (activePanel.id) info.panelId = activePanel.id;
                      else {
                        var sel = buildSelector(activePanel);
                        if (sel) info.sel = sel;
                      }
                    }
                  }
                  if (location.hash) info.hash = location.hash;
                  return Object.keys(info).length > 0 ? JSON.stringify(info) : '';
                } catch (e) {
                  return '';
                }
              }

              function reportReadingStateIfChanged(force) {
                try {
                  var key = detectActivePanelKey();
                  if (force || key !== lastReportedPanelKey) {
                    lastReportedPanelKey = key;
                    if (window.InkHtmlAndroid && window.InkHtmlAndroid.onReadingStateChanged) {
                      window.InkHtmlAndroid.onReadingStateChanged(key, window.scrollY || 0);
                    }
                  }
                } catch (e) {}
              }

              function restoreActivePanelInternal(panelKey) {
                try {
                  if (!panelKey) return false;
                  var info = null;
                  if (panelKey.charAt(0) === '{') {
                    info = JSON.parse(panelKey);
                  } else {
                    info = { hash: panelKey };
                  }
                  var restored = false;
                  if (info.ch) {
                    var chVal = isNaN(Number(info.ch)) ? info.ch : Number(info.ch);
                    if (typeof window.switchChapter === 'function') {
                      window.switchChapter(chVal, '__ink_no_scroll__');
                      restored = true;
                    } else {
                      var chPanel = document.querySelector('.chapter-panel[data-ch="' + info.ch + '"]');
                      if (chPanel) {
                        activatePanelElement(chPanel);
                        restored = true;
                      }
                    }
                  }
                  if (!restored && info.panelId) {
                    var pById = document.getElementById(info.panelId);
                    if (pById) {
                      activatePanelElement(pById);
                      restored = true;
                    }
                  }
                  if (!restored && info.sel) {
                    var pBySel = null;
                    try { pBySel = document.querySelector(info.sel); } catch (e) {}
                    if (pBySel) {
                      activatePanelElement(pBySel);
                      restored = true;
                    }
                  }
                  if (info.hash && location.hash !== info.hash) {
                    try { location.hash = info.hash; } catch (e) {}
                  }
                  if (restored) {
                    notifyMutatedImmediate();
                  }
                  reportReadingStateIfChanged(true);
                  return restored;
                } catch (e) {
                  return false;
                }
              }

              var mutateTimer = null;
              var transitionTimer = null;
              var scrollSettleTimer = null;
              function hasAnyVisibleOverlay() {
                var list = document.querySelectorAll('dialog[open], [role="dialog"], [role="alertdialog"], [role="tooltip"], [aria-modal="true"], .term-popover, .popover, .popup, .modal-card, .modal-content, .modal-dialog, .modal-box, .drawer, .notes-drawer, .sidebar, aside, .viewer-overlay');
                for (var i = 0; i < list.length; i++) {
                  if (isVisible(list[i]) && isOnScreen(list[i]) && isDynamicOverlayElement(list[i])) return true;
                }
                return false;
              }
              function notifyScrollSettled() {
                if (scrollSettleTimer) clearTimeout(scrollSettleTimer);
                scrollSettleTimer = setTimeout(notifyMutatedImmediate, 60);
              }
              function notifyMutatedImmediate() {
                if (mutateTimer) clearTimeout(mutateTimer);
                if (transitionTimer) clearTimeout(transitionTimer);
                syncDomInkOverlaysImmediate();
                reportReadingStateIfChanged(false);
                if (window.InkHtmlAndroid && window.InkHtmlAndroid.onDomLayoutMutated) {
                  window.InkHtmlAndroid.onDomLayoutMutated();
                }
              }
              function notifyMutated() {
                if (internalDomMutationDepth > 0) return;
                syncDomInkOverlaysImmediate();
                if (mutateTimer) clearTimeout(mutateTimer);
                if (transitionTimer) clearTimeout(transitionTimer);
                mutateTimer = setTimeout(notifyMutatedImmediate, 40);
                transitionTimer = setTimeout(notifyMutatedImmediate, 260);
              }

              mo = new MutationObserver(function(records) {
                if (internalDomMutationDepth > 0) return;
                if (!hasExternalMutations(records)) return;
                notifyMutated();
              });
              if (document.body) {
                mo.observe(document.body, {
                  childList: true,
                  subtree: true,
                  characterData: true,
                  attributes: true,
                  attributeFilter: ['open', 'class', 'style', 'hidden', 'aria-expanded', 'data-term', 'data-id']
                });
              }
              if (window.ResizeObserver && document.body) {
                new ResizeObserver(notifyMutated).observe(document.body);
              }
              document.addEventListener('click', notifyMutated, true);
              document.addEventListener('toggle', notifyMutated, true);
              document.addEventListener('focusin', function() {
                scheduleClampDropdowns();
                setTimeout(scheduleClampDropdowns, 180);
              }, true);
              document.addEventListener('input', function() {
                scheduleClampDropdowns();
                setTimeout(scheduleClampDropdowns, 60);
                setTimeout(scheduleClampDropdowns, 180);
              }, true);
              document.addEventListener('transitionend', function() {
                scheduleClampDropdowns();
                notifyMutated();
              }, true);
              document.addEventListener('scroll', function() {
                if (hasAnyVisibleOverlay()) notifyScrollSettled();
              }, true);
              window.addEventListener('scroll', function() {
                if (window.InkHtmlAndroid && window.InkHtmlAndroid.onLayoutScroll) {
                  window.InkHtmlAndroid.onLayoutScroll(window.scrollX || 0, window.scrollY || 0);
                }
                if (hasAnyVisibleOverlay()) notifyScrollSettled();
              }, { passive: true });
              if (window.visualViewport) {
                window.visualViewport.addEventListener('resize', function() {
                  reportViewport();
                  notifyMutated();
                });
                window.visualViewport.addEventListener('scroll', function() {
                  reportViewport();
                  if (hasAnyVisibleOverlay()) notifyScrollSettled();
                });
              }
              window.addEventListener('resize', function() {
                reportViewport();
                notifyMutated();
              });
              window.addEventListener('hashchange', function() {
                if (window.InkHtmlAndroid && window.InkHtmlAndroid.onHashChanged) {
                  window.InkHtmlAndroid.onHashChanged(location.hash || '');
                }
                reportReadingStateIfChanged(true);
                notifyMutated();
              });
              window.addEventListener('popstate', function() {
                if (window.InkHtmlAndroid && window.InkHtmlAndroid.onHashChanged) {
                  window.InkHtmlAndroid.onHashChanged(location.hash || '');
                }
                reportReadingStateIfChanged(true);
                notifyMutated();
              });
              if (window.InkHtmlAndroid && window.InkHtmlAndroid.onHashChanged) {
                window.InkHtmlAndroid.onHashChanged(location.hash || '');
              }
              reportReadingStateIfChanged(true);
            })();
        """.trimIndent()
    }
}
