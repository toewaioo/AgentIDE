package com.agentide.editor.lsp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LspDiagnosticMappingTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun diagnosticJson(severity: Int?): String = buildString {
        append("""{"range":{"start":{"line":4,"character":2},"end":{"line":4,"character":9}},""")
        if (severity != null) append(""""severity":$severity,""")
        append(""""message":"Undefined variable 'x'","source":"pyright"}""")
    }

    @Test
    fun `severity 1 maps to error`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(1)).jsonObject)
        assertEquals(LspDiagnosticSeverity.ERROR, diag.severity)
        assertEquals("error", diag.toEditorDiagnostic("main.py").severity)
    }

    @Test
    fun `severity 2 maps to warning`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(2)).jsonObject)
        assertEquals("warning", diag.toEditorDiagnostic("main.py").severity)
    }

    @Test
    fun `severity 3 maps to info`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(3)).jsonObject)
        assertEquals("info", diag.toEditorDiagnostic("main.py").severity)
    }

    @Test
    fun `severity 4 maps to hint`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(4)).jsonObject)
        assertEquals("hint", diag.toEditorDiagnostic("main.py").severity)
    }

    @Test
    fun `absent severity defaults to error`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(null)).jsonObject)
        assertEquals(LspDiagnosticSeverity.ERROR, diag.severity)
    }

    @Test
    fun `range and message survive the mapping unchanged`() {
        val diag = parseLspDiagnostic("file:///main.py", json.parseToJsonElement(diagnosticJson(1)).jsonObject)
            .toEditorDiagnostic("main.py")
        assertEquals("main.py", diag.path)
        assertEquals(4, diag.line)
        assertEquals(2, diag.column)
        assertEquals(4, diag.endLine)
        assertEquals(9, diag.endColumn)
        assertEquals("Undefined variable 'x'", diag.message)
        assertEquals("pyright", diag.source)
    }

    @Test
    fun `diagnostic without source maps source to null`() {
        val raw = """{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},"severity":2,"message":"m"}"""
        val diag = parseLspDiagnostic("file:///a.ts", json.parseToJsonElement(raw).jsonObject)
        assertNull(diag.source)
        assertNull(diag.toEditorDiagnostic("a.ts").source)
    }
}
