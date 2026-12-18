package com.inkhtml.app.model

import com.google.gson.Gson
import com.inkhtml.app.data.NoteRepository
import com.inkhtml.app.data.PreferencesStore
import com.inkhtml.app.ui.ReaderActivity
import com.inkhtml.app.web.WebAnchorBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelAndBridgeLogicTest {

    private val gson = Gson()

    @Test
    fun parseStylusConfigJson_legacyJsonWithoutThreshold_defaultsToEight() {
        val legacyJson = """
            {
              "doubleTapAction": "TOGGLE_PEN_ERASER",
              "palmSensitivity": "MEDIUM",
              "palmCooldownMs": 350,
              "showHoverCursor": true,
              "showAnchorFrames": true,
              "allowFingerDraw": false
            }
        """.trimIndent()
        val parsed = PreferencesStore.parseStylusConfigJson(legacyJson)
        assertEquals(8, parsed.anchorFrameRevealStrokeCount)
        assertTrue(parsed.showAnchorFrames)
        assertTrue(parsed.autoReturnFromEmptyErase)
    }

    @Test
    fun parseStylusConfigJson_clampsThresholdIntoValidRange() {
        val low = PreferencesStore.parseStylusConfigJson("""{"anchorFrameRevealStrokeCount": 0}""")
        val mid = PreferencesStore.parseStylusConfigJson("""{"anchorFrameRevealStrokeCount": 14}""")
        val high = PreferencesStore.parseStylusConfigJson("""{"anchorFrameRevealStrokeCount": 99}""")
        assertEquals(1, low.anchorFrameRevealStrokeCount)
        assertEquals(14, mid.anchorFrameRevealStrokeCount)
        assertEquals(20, high.anchorFrameRevealStrokeCount)
    }

    @Test
    fun normalizeDocument_legacyJsonWithoutReadingStateFields_usesSafeDefaults() {
        val legacyJson = """
            {
              "version": 1,
              "docId": "doc_1",
              "title": "Legacy",
              "activeLayerId": "layer_1",
              "lastScrollX": 0,
              "lastScrollY": 1050,
              "lastScale": 2.625,
              "layers": [{"id": "layer_1", "name": "默认笔记", "visible": true, "locked": false, "strokes": []}]
            }
        """.trimIndent()
        val raw = gson.fromJson(legacyJson, InkDocument::class.java)
        val normalized = NoteRepository.normalizeDocument(raw)

        assertEquals(0f, normalized.lastDocScrollYCss, 0.001f)
        assertEquals(1f, normalized.lastCanvasZoom, 0.001f)
        assertEquals("", normalized.lastActivePanelKey)
        // Legacy fallback computes CSS scroll Y from lastScrollY / lastScale
        assertEquals(400f, ReaderActivity.resolveSavedDocScrollYCss(normalized), 0.1f)
        assertNull(ReaderActivity.resolveSavedCanvasZoom(normalized))
    }

    @Test
    fun readingPositionHelpers_preferDocScrollYCssAndExplicitZoom() {
        val doc = InkDocument(
            docId = "doc_2",
            title = "Modern",
            activeLayerId = "l1",
            lastScrollY = 500,
            lastScale = 2.0f,
            lastDocScrollYCss = 1234.5f,
            lastCanvasZoom = 1.45f,
            lastActivePanelKey = """{"ch":"5","panelId":"chapter-5"}""",
            layers = mutableListOf(InkLayer(id = "l1", name = "Main"))
        )
        assertEquals(1234.5f, ReaderActivity.resolveSavedDocScrollYCss(doc), 0.01f)
        assertEquals(1.45f, ReaderActivity.resolveSavedCanvasZoom(doc)!!, 0.001f)
        for (z in listOf(0.995f, 1f, 1.005f)) {
            assertEquals(z, ReaderActivity.resolveSavedCanvasZoom(doc.copy(lastCanvasZoom = z))!!, 0f)
        }
    }

    @Test
    fun parseFindSearchResultJson_parsesCrossChapterMatches() {
        val json = """
            {
              "query": "补体",
              "total": 2,
              "activeIndex": 1,
              "capped": false,
              "items": [
                {"index": 0, "section": "第01章 总论", "snippet": "…天然免疫包括补体系统…", "matchStart": 7, "matchLength": 2},
                {"index": 1, "section": "第03章 补体系统", "snippet": "补体经典激活途径…", "matchStart": 0, "matchLength": 2}
              ]
            }
        """.trimIndent()
        val parsed = WebAnchorBridge.parseFindSearchResultJson(json)
        assertEquals("补体", parsed.query)
        assertEquals(2, parsed.total)
        assertEquals(1, parsed.activeIndex)
        assertFalse(parsed.capped)
        assertEquals(2, parsed.items.size)
        assertEquals("第03章 补体系统", parsed.items[1].section)
        assertEquals(0, parsed.items[1].matchStart)
        assertEquals(2, parsed.items[1].matchLength)
    }

    @Test
    fun bridgeJs_containsMutationGuardIncrementalDiffAndSearchEngine() {
        val js = WebAnchorBridge.BRIDGE_JS
        assertTrue(js.contains("function runInternalDomMutation"))
        assertTrue(js.contains("mo.takeRecords()"))
        assertTrue(js.contains("data-stroke-id"))
        assertTrue(js.contains("scheduleDomInkCommit"))
        assertTrue(js.contains("findInDocument"))
        assertTrue(js.contains("restoreActivePanel"))
    }
}
