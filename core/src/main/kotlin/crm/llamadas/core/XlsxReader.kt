package crm.llamadas.core

import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Lector mínimo de .xlsx (primera hoja visible) sin dependencias externas. */
object XlsxReader {

    fun read(input: InputStream): List<List<String>> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) files[e.name.removePrefix("/")] = zip.readBytes()
            }
        }
        val shared = files["xl/sharedStrings.xml"]?.let { parseShared(it) } ?: emptyList()
        val sheetPath = firstSheetPath(files) ?: error("El Excel no tiene hojas")
        val sheet = files[sheetPath] ?: error("No se encuentra la hoja $sheetPath")
        return parseSheet(sheet, shared)
    }

    private fun dom(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement

    private fun Element.children(local: String): List<Element> {
        val out = ArrayList<Element>()
        val nl = getElementsByTagNameNS("*", local)
        for (i in 0 until nl.length) out.add(nl.item(i) as Element)
        return out
    }

    private fun firstSheetPath(files: Map<String, ByteArray>): String? {
        val wb = files["xl/workbook.xml"]?.let { dom(it) } ?: return files.keys.filter {
            it.startsWith("xl/worksheets/sheet")
        }.minOrNull()
        val rels = files["xl/_rels/workbook.xml.rels"]?.let { dom(it) }
        val sheets = wb.children("sheet")
        // Dynamics añade hojas ocultas: nos quedamos con la primera visible
        val sheet = sheets.firstOrNull { it.getAttribute("state").let { s -> s.isEmpty() || s == "visible" } }
            ?: sheets.firstOrNull() ?: return null
        val rid = sheet.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
        val target = rels?.children("Relationship")?.firstOrNull { it.getAttribute("Id") == rid }
            ?.getAttribute("Target") ?: return "xl/worksheets/sheet1.xml"
        return if (target.startsWith("/")) target.removePrefix("/") else "xl/" + target
    }

    private fun parseShared(bytes: ByteArray): List<String> =
        dom(bytes).children("si").map { si -> si.children("t").joinToString("") { it.textContent } }

    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) {
            if (!ch.isLetter()) break
            n = n * 26 + (ch.uppercaseChar() - 'A' + 1)
        }
        return n - 1
    }

    private fun parseSheet(bytes: ByteArray, shared: List<String>): List<List<String>> {
        val rows = ArrayList<List<String>>()
        for (row in dom(bytes).children("row")) {
            val cells = ArrayList<String>()
            var next = 0
            for (c in row.children("c")) {
                val ref = c.getAttribute("r")
                val idx = if (ref.isNotEmpty()) colIndex(ref) else next
                while (cells.size < idx) cells.add("")
                val type = c.getAttribute("t")
                val v = c.children("v").firstOrNull()?.textContent ?: ""
                val value = when (type) {
                    "s" -> v.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                    "inlineStr" -> c.children("t").joinToString("") { it.textContent }
                    else -> v
                }
                cells.add(value.trim())
                next = idx + 1
            }
            rows.add(cells)
        }
        return rows
    }
}

/** Lector CSV sencillo (separador ; o , detectado automáticamente). */
object CsvReader {
    fun read(input: InputStream): List<List<String>> {
        val text = input.readBytes().toString(Charsets.UTF_8).removePrefix("﻿")
        val firstLine = text.lineSequence().firstOrNull() ?: return emptyList()
        val sep = if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
        val rows = ArrayList<List<String>>()
        var cur = ArrayList<String>()
        val sb = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                quoted && ch == '"' && i + 1 < text.length && text[i + 1] == '"' -> { sb.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == sep -> { cur.add(sb.toString().trim()); sb.clear() }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    cur.add(sb.toString().trim()); sb.clear(); rows.add(cur); cur = ArrayList()
                }
                else -> sb.append(ch)
            }
            i++
        }
        if (sb.isNotEmpty() || cur.isNotEmpty()) { cur.add(sb.toString().trim()); rows.add(cur) }
        return rows.filter { r -> r.any { it.isNotEmpty() } }
    }
}
