package com.inkhtml.app.export

import com.google.gson.Gson
import com.inkhtml.app.model.InkDocument

object HtmlExporter {

    private val gson = Gson()

    fun exportAnnotatedHtml(rawHtml: String, inkDocument: InkDocument): String {
        val jsonPayload = gson.toJson(inkDocument)
            .replace("</", "<\\/")
            .replace("<!--", "<\\!--")

        val snippet = buildInjectionSnippet(jsonPayload)

        val bodyMatch = Regex("</body>", RegexOption.IGNORE_CASE).find(rawHtml)
        val htmlMatch = Regex("</html>", RegexOption.IGNORE_CASE).find(rawHtml)

        return when {
            bodyMatch != null -> {
                val idx = bodyMatch.range.first
                rawHtml.substring(0, idx) + snippet + "\n" + rawHtml.substring(idx)
            }
            htmlMatch != null -> {
                val idx = htmlMatch.range.first
                rawHtml.substring(0, idx) + snippet + "\n" + rawHtml.substring(idx)
            }
            else -> rawHtml + "\n" + snippet
        }
    }

    private fun buildInjectionSnippet(escapedJson: String): String {
        return """
<!-- InkHTML Annotated Export Runtime -->
<style>
  #inkhtml-export-svg {
    position: absolute;
    left: 0;
    top: 0;
    width: 100%;
    pointer-events: none;
    z-index: 2147483000;
    overflow: visible;
  }
  #inkhtml-export-panel {
    position: fixed;
    right: 16px;
    bottom: 16px;
    z-index: 2147483001;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    background: rgba(255, 255, 255, 0.94);
    backdrop-filter: blur(10px);
    border: 1px solid rgba(15, 23, 42, 0.12);
    border-radius: 14px;
    box-shadow: 0 8px 28px rgba(15, 23, 42, 0.14);
    padding: 10px 14px;
    color: #0f172a;
    font-size: 13px;
    max-width: 240px;
  }
  #inkhtml-export-panel button {
    background: #2563eb;
    color: #fff;
    border: none;
    border-radius: 8px;
    padding: 6px 12px;
    font-size: 12px;
    font-weight: 600;
    cursor: pointer;
    width: 100%;
  }
  #inkhtml-export-layers {
    margin-top: 8px;
    display: flex;
    flex-direction: column;
    gap: 4px;
  }
  #inkhtml-export-layers label {
    display: flex;
    align-items: center;
    gap: 6px;
    cursor: pointer;
    user-select: none;
  }
</style>
<svg id="inkhtml-export-svg" xmlns="http://www.w3.org/2000/svg"></svg>
<div id="inkhtml-export-panel">
  <button id="inkhtml-toggle-btn" type="button">隐藏手写笔记</button>
  <div id="inkhtml-export-layers"></div>
</div>
<script id="inkhtml-export-data" type="application/json">$escapedJson</script>
<script>
(function() {
  var dataEl = document.getElementById('inkhtml-export-data');
  var svg = document.getElementById('inkhtml-export-svg');
  var panel = document.getElementById('inkhtml-export-panel');
  var toggleBtn = document.getElementById('inkhtml-toggle-btn');
  var layersEl = document.getElementById('inkhtml-export-layers');
  if (!dataEl || !svg) return;

  var doc = JSON.parse(dataEl.textContent || '{}');
  var showInk = true;
  var layerVisibility = {};
  (doc.layers || []).forEach(function(l) {
    layerVisibility[l.id] = l.visible !== false;
  });

  function argbToCss(argb, overrideAlpha) {
    var u = argb >>> 0;
    var a = overrideAlpha !== undefined ? overrideAlpha : ((u >>> 24) & 255) / 255;
    var r = (u >>> 16) & 255;
    var g = (u >>> 8) & 255;
    var b = u & 255;
    return 'rgba(' + r + ',' + g + ',' + b + ',' + a.toFixed(3) + ')';
  }

  function isElementVisible(el) {
    if (!el || !el.isConnected) return false;
    var cur = el;
    while (cur && cur.nodeType === 1) {
      if (cur.tagName === 'DETAILS' && !cur.open) {
        var inSum = el.closest && el.closest('summary');
        if (!inSum || !cur.contains(inSum)) return false;
      }
      var st = window.getComputedStyle(cur);
      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
      cur = cur.parentElement;
    }
    var rect = el.getBoundingClientRect();
    return rect.width > 0.5 && rect.height > 0.5;
  }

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

  function computeAnchorOffset(anchor) {
    if (!anchor || !anchor.selector) return { dx: 0, dy: 0, visible: true };
    try {
      var parsed = splitAnchorKey(anchor.selector);
      var el = document.querySelector(parsed.rawSel);
      if (!el || !isElementVisible(el)) return { dx: 0, dy: 0, visible: false };
      if (parsed.contentKey && computeOverlayContentKey(el) !== parsed.contentKey) {
        return { dx: 0, dy: 0, visible: false };
      }
      var r = el.getBoundingClientRect();
      return {
        dx: (r.left + window.scrollX) - (anchor.initialRectLeft || 0),
        dy: (r.top + window.scrollY) - (anchor.initialRectTop || 0),
        visible: true
      };
    } catch (e) {
      return { dx: 0, dy: 0, visible: true };
    }
  }

  function buildSmoothSvgPath(pts, dx, dy) {
    if (!pts || pts.length === 0) return '';
    if (pts.length === 1) {
      var x = (pts[0].x + dx).toFixed(2);
      var y = (pts[0].y + dy).toFixed(2);
      return 'M ' + x + ' ' + y + ' l 0.1 0.1';
    }
    var d = 'M ' + (pts[0].x + dx).toFixed(2) + ' ' + (pts[0].y + dy).toFixed(2);
    if (pts.length === 2) {
      return d + ' L ' + (pts[1].x + dx).toFixed(2) + ' ' + (pts[1].y + dy).toFixed(2);
    }
    for (var i = 1; i < pts.length - 1; i++) {
      var cx = pts[i].x + dx;
      var cy = pts[i].y + dy;
      var nx = pts[i + 1].x + dx;
      var ny = pts[i + 1].y + dy;
      var mx = ((cx + nx) * 0.5).toFixed(2);
      var my = ((cy + ny) * 0.5).toFixed(2);
      d += ' Q ' + cx.toFixed(2) + ' ' + cy.toFixed(2) + ' ' + mx + ' ' + my;
    }
    var last = pts[pts.length - 1];
    d += ' L ' + (last.x + dx).toFixed(2) + ' ' + (last.y + dy).toFixed(2);
    return d;
  }

  var isSyncingSpacers = false;
  function syncExportSpacers(expansions) {
    isSyncingSpacers = true;
    try {
      Object.keys(expansions || {}).forEach(function(sel) {
        var exp = expansions[sel];
        var extraH = exp ? (exp.extraHeight || 0) : 0;
        if (extraH <= 2) return;
        var parsed = splitAnchorKey(sel);
        var el = null;
        try { el = document.querySelector(parsed.rawSel); } catch (e) {}
        if (!el) return;
        var vis = showInk && isElementVisible(el);
        if (vis && parsed.contentKey && computeOverlayContentKey(el) !== parsed.contentKey) {
          vis = false;
        }
        var t = el.tagName;
        var canChild = (t === 'DIV' || t === 'DETAILS' || t === 'SECTION' || t === 'ARTICLE' || t === 'LI' || t === 'BLOCKQUOTE' || t === 'FIELDSET' || t === 'FIGURE' || t === 'FORM');
        var node = null;
        if (canChild) {
          for (var i = 0; i < el.children.length; i++) {
            var c = el.children[i];
            if (c.classList && c.classList.contains('inkhtml-dom-spacer') && c.getAttribute('data-ink-for') === sel) {
              node = c; break;
            }
          }
        } else {
          var sib = el.nextElementSibling;
          if (sib && sib.classList && sib.classList.contains('inkhtml-dom-spacer') && sib.getAttribute('data-ink-after-for') === sel) {
            node = sib;
          }
        }
        if (!node) {
          node = document.createElement('div');
          node.className = 'inkhtml-dom-spacer';
          node.style.height = extraH.toFixed(1) + 'px';
          node.style.marginTop = '8px';
          node.style.borderRadius = '10px';
          node.style.border = '1px solid #e2e8f0';
          node.style.backgroundColor = '#fffdf9';
          node.style.backgroundImage = 'radial-gradient(#cbd5e1 1px, transparent 1px)';
          node.style.backgroundSize = '20px 20px';
          node.style.pointerEvents = 'none';
          node.style.boxSizing = 'border-box';
          if (canChild) {
            node.setAttribute('data-ink-for', sel);
            el.appendChild(node);
          } else if (el.parentNode) {
            node.setAttribute('data-ink-after-for', sel);
            el.parentNode.insertBefore(node, el.nextSibling);
          }
        }
        node.style.display = vis ? 'block' : 'none';
      });
    } finally {
      setTimeout(function() { isSyncingSpacers = false; }, 0);
    }
  }

  function render() {
    var expansions = doc.anchorExpansions || {};
    syncExportSpacers(expansions);

    var docH = Math.max(document.documentElement.scrollHeight, document.body ? document.body.scrollHeight : 0);
    var docW = Math.max(document.documentElement.scrollWidth, window.innerWidth);
    (doc.layers || []).forEach(function(layer) {
      if (!layerVisibility[layer.id]) return;
      (layer.strokes || []).forEach(function(s) {
        (s.points || []).forEach(function(p) {
          if (p.x + 32 > docW) docW = p.x + 32;
        });
      });
    });
    svg.setAttribute('width', docW);
    svg.setAttribute('height', docH);
    svg.setAttribute('viewBox', '0 0 ' + docW + ' ' + docH);
    svg.innerHTML = '';
    if (!showInk) return;

    var ns = 'http://www.w3.org/2000/svg';
    var expandedSelectors = [];
    var expandedSet = {};
    Object.keys(expansions).forEach(function(sel) {
      var exp = expansions[sel];
      if (!exp || (exp.extraWidth || 0) <= 2) return;
      try {
        var parsed = splitAnchorKey(sel);
        var el = document.querySelector(parsed.rawSel);
        if (!el || !isElementVisible(el)) return;
        if (parsed.contentKey && computeOverlayContentKey(el) !== parsed.contentKey) return;
        expandedSelectors.push(sel);
        expandedSet[sel] = true;
      } catch (e) {}
    });

    function appendSvgStroke(s) {
      var off = computeAnchorOffset(s.anchor);
      if (!off.visible) return;
      var pts = s.points || [];
      if (pts.length === 0) return;

      if (s.tool === 'SHAPE' && pts.length >= 2) {
        var p1 = pts[0], p2 = pts[pts.length - 1];
        var x1 = p1.x + off.dx, y1 = p1.y + off.dy;
        var x2 = p2.x + off.dx, y2 = p2.y + off.dy;
        var color = argbToCss(s.color, s.alpha || 1);
        if (s.shapeType === 'RECTANGLE') {
          var rect = document.createElementNS(ns, 'rect');
          rect.setAttribute('x', Math.min(x1, x2));
          rect.setAttribute('y', Math.min(y1, y2));
          rect.setAttribute('width', Math.abs(x2 - x1));
          rect.setAttribute('height', Math.abs(y2 - y1));
          rect.setAttribute('fill', 'none');
          rect.setAttribute('stroke', color);
          rect.setAttribute('stroke-width', s.width);
          svg.appendChild(rect);
        } else if (s.shapeType === 'OVAL') {
          var ell = document.createElementNS(ns, 'ellipse');
          ell.setAttribute('cx', (x1 + x2) * 0.5);
          ell.setAttribute('cy', (y1 + y2) * 0.5);
          ell.setAttribute('rx', Math.abs(x2 - x1) * 0.5);
          ell.setAttribute('ry', Math.abs(y2 - y1) * 0.5);
          ell.setAttribute('fill', 'none');
          ell.setAttribute('stroke', color);
          ell.setAttribute('stroke-width', s.width);
          svg.appendChild(ell);
        } else {
          var d = 'M ' + x1 + ' ' + y1 + ' L ' + x2 + ' ' + y2;
          if (s.shapeType === 'ARROW') {
            var len = Math.hypot(x2 - x1, y2 - y1);
            if (len > 8) {
              var head = Math.min(32, Math.max(14, len * 0.22));
              var ang = Math.atan2(y2 - y1, x2 - x1);
              var w = 28 * Math.PI / 180;
              d += ' M ' + (x2 - head * Math.cos(ang - w)) + ' ' + (y2 - head * Math.sin(ang - w)) +
                   ' L ' + x2 + ' ' + y2 +
                   ' L ' + (x2 - head * Math.cos(ang + w)) + ' ' + (y2 - head * Math.sin(ang + w));
            }
          }
          var shPath = document.createElementNS(ns, 'path');
          shPath.setAttribute('d', d);
          shPath.setAttribute('fill', 'none');
          shPath.setAttribute('stroke', color);
          shPath.setAttribute('stroke-width', s.width);
          shPath.setAttribute('stroke-linecap', 'round');
          shPath.setAttribute('stroke-linejoin', 'round');
          if (s.shapeType === 'DASHED_LINE') shPath.setAttribute('stroke-dasharray', '12,8');
          svg.appendChild(shPath);
        }
        return;
      }

      var pathEl = document.createElementNS(ns, 'path');
      pathEl.setAttribute('d', buildSmoothSvgPath(pts, off.dx, off.dy));
      pathEl.setAttribute('fill', 'none');
      pathEl.setAttribute('stroke-linecap', s.tool === 'HIGHLIGHTER' ? 'square' : 'round');
      pathEl.setAttribute('stroke-linejoin', 'round');
      pathEl.setAttribute('stroke-width', s.width);
      pathEl.setAttribute('stroke', argbToCss(s.color, s.tool === 'HIGHLIGHTER' ? 0.36 : (s.alpha || 1)));
      if (s.tool === 'HIGHLIGHTER') pathEl.style.mixBlendMode = 'multiply';
      svg.appendChild(pathEl);
    }

    // Pass 1: base strokes (not belonging to expanded cards)
    (doc.layers || []).forEach(function(layer) {
      if (!layerVisibility[layer.id]) return;
      (layer.strokes || []).forEach(function(s) {
        if (s.anchor && expandedSet[s.anchor.selector]) return;
        appendSvgStroke(s);
      });
    });

    // Pass 2: each expanded card's opaque paper followed by its strokes
    expandedSelectors.forEach(function(sel) {
      var exp = expansions[sel];
      try {
        var parsed = splitAnchorKey(sel);
        var el = document.querySelector(parsed.rawSel);
        if (!el || !isElementVisible(el)) return;
        if (parsed.contentKey && computeOverlayContentKey(el) !== parsed.contentKey) return;
        var r = el.getBoundingClientRect();
        var origL = r.left + window.scrollX;
        var origT = r.top + window.scrollY;
        var origW = r.width;
        var t = el.tagName;
        var canChild = (t === 'DIV' || t === 'DETAILS' || t === 'SECTION' || t === 'ARTICLE' || t === 'LI' || t === 'BLOCKQUOTE' || t === 'FIELDSET' || t === 'FIGURE' || t === 'FORM');
        var fullH = canChild ? r.height : (r.height + (exp.extraHeight || 0));
        var origH = fullH;
        var fullW = origW + (exp.extraWidth || 0);
        if (origL + fullW + 16 > docW) {
          docW = origL + fullW + 16;
          svg.setAttribute('width', docW);
          svg.setAttribute('viewBox', '0 0 ' + docW + ' ' + docH);
        }
        var d = 'M ' + origL + ' ' + origT +
                ' h ' + fullW + ' v ' + fullH + ' h ' + (-fullW) + ' Z' +
                ' M ' + origL + ' ' + origT +
                ' v ' + origH + ' h ' + origW + ' v ' + (-origH) + ' Z';
        var paper = document.createElementNS(ns, 'path');
        paper.setAttribute('d', d);
        paper.setAttribute('fill', '#fffdf9');
        paper.setAttribute('fill-rule', 'evenodd');
        paper.setAttribute('stroke', '#cbd5e1');
        paper.setAttribute('stroke-width', '1');
        svg.appendChild(paper);
      } catch (e) {}

      (doc.layers || []).forEach(function(layer) {
        if (!layerVisibility[layer.id]) return;
        (layer.strokes || []).forEach(function(s) {
          if (!s.anchor || s.anchor.selector !== sel) return;
          appendSvgStroke(s);
        });
      });
    });
  }

  function buildLayerUi() {
    if (!layersEl) return;
    layersEl.innerHTML = '';
    (doc.layers || []).forEach(function(layer) {
      var label = document.createElement('label');
      var cb = document.createElement('input');
      cb.type = 'checkbox';
      cb.checked = !!layerVisibility[layer.id];
      cb.addEventListener('change', function() {
        layerVisibility[layer.id] = cb.checked;
        render();
      });
      var txt = document.createElement('span');
      txt.textContent = layer.name + ' (' + (layer.strokes ? layer.strokes.length : 0) + ')';
      label.appendChild(cb);
      label.appendChild(txt);
      layersEl.appendChild(label);
    });
  }

  if (toggleBtn) {
    toggleBtn.addEventListener('click', function() {
      showInk = !showInk;
      toggleBtn.textContent = showInk ? '隐藏手写笔记' : '显示手写笔记';
      render();
    });
  }

  buildLayerUi();
  render();

  var timer = null;
  function scheduleRender() {
    if (isSyncingSpacers) return;
    if (timer) clearTimeout(timer);
    timer = setTimeout(render, 60);
  }
  window.addEventListener('resize', scheduleRender);
  window.addEventListener('hashchange', scheduleRender);
  document.addEventListener('toggle', scheduleRender, true);
  if (document.body && window.MutationObserver) {
    new MutationObserver(scheduleRender).observe(document.body, {
      childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ['open', 'class', 'style', 'hidden', 'data-term', 'data-id']
    });
  }
})();
</script>
""".trimIndent()
    }
}
