package com.inkhtml.app.export

import com.inkhtml.app.model.InkDocument
import com.inkhtml.app.model.InkLayer
import com.inkhtml.app.model.InkStroke
import com.inkhtml.app.model.StrokePoint
import com.inkhtml.app.model.ToolType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlExporterTest {

    @Test
    fun exportAnnotatedHtml_injectsRuntimeBeforeClosingBodyAndEscapesScriptTags() {
        val rawHtml = "<!DOCTYPE html><html><body><h1>Hello</h1></body></html>"
        val layer = InkLayer(
            id = "l1",
            name = "</script><script>alert(1)</script>",
            strokes = mutableListOf(
                InkStroke(
                    id = "s1",
                    tool = ToolType.BALLPOINT,
                    color = 0xFFFF0000.toInt(),
                    width = 4f,
                    points = listOf(StrokePoint(10f, 10f), StrokePoint(50f, 50f))
                )
            )
        )
        val doc = InkDocument(
            docId = "d1",
            title = "Test",
            activeLayerId = "l1",
            layers = mutableListOf(layer)
        )

        val exported = HtmlExporter.exportAnnotatedHtml(rawHtml, doc)
        assertTrue(exported.contains("inkhtml-export-svg"))
        assertTrue(exported.contains("inkhtml-export-data"))
        assertTrue(exported.indexOf("inkhtml-export-data") < exported.indexOf("</body>"))
        assertFalse(exported.contains("</script><script>alert(1)"))
    }

    @Test
    fun exportAnnotatedHtml_handlesMinimalHtmlWithoutBodyTag() {
        val rawHtml = "<div>Fragment</div>"
        val doc = InkDocument(
            docId = "d2",
            title = "Frag",
            activeLayerId = "l1",
            layers = mutableListOf(InkLayer(id = "l1", name = "Main"))
        )

        val exported = HtmlExporter.exportAnnotatedHtml(rawHtml, doc)
        assertTrue(exported.startsWith("<div>Fragment</div>"))
        assertTrue(exported.contains("inkhtml-export-panel"))
    }
}
