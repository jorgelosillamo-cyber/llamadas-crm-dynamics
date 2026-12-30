package crm.llamadas.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Rellena una plantilla exportada de Dynamics 365 conservando todo lo que Dynamics
 * necesita para aceptarla (hoja oculta "hiddenSheet", tabla, estilos, validaciones).
 * Solo se cambian las filas de datos de la hoja visible; las columnas se rellenan por
 * el nombre de su cabecera, así el orden es siempre el de la plantilla.
 */
object TemplateXlsx {

    class Template(val headers: List<String>)

    private fun unzip(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (!e.isDirectory) files[e.name] = zip.readBytes()
            }
        }
        return files
    }

    private fun text(b: ByteArray) = b.toString(Charsets.UTF_8)

    private fun attr(tag: String, name: String) = Regex("""\b$name="([^"]*)"""").find(tag)?.groupValues?.get(1)

    private fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = (base.substringBeforeLast('/', "") + "/" + target).split('/').filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (p in parts) if (p == "..") out.removeLastOrNull() else if (p != ".") out.add(p)
        return out.joinToString("/")
    }

    /** Ruta de la hoja visible (la de datos). */
    private fun dataSheetPath(files: Map<String, ByteArray>): String {
        val wb = text(files["xl/workbook.xml"] ?: error("Plantilla sin workbook.xml"))
        val sheet = Regex("""<(?:\w+:)?sheet\b[^>]*>""").findAll(wb).map { it.value }
            .firstOrNull { attr(it, "state").let { s -> s == null || s == "visible" } } ?: error("Plantilla sin hoja visible")
        val rid = Regex("""\br:id="([^"]*)"""").find(sheet)?.groupValues?.get(1) ?: error("Hoja sin r:id")
        val rels = text(files["xl/_rels/workbook.xml.rels"] ?: error("Plantilla sin relaciones"))
        val rel = Regex("""<(?:\w+:)?Relationship\b[^>]*>""").findAll(rels).map { it.value }.first { attr(it, "Id") == rid }
        return resolve("xl/workbook.xml", attr(rel, "Target")!!)
    }

    private fun sharedStrings(files: Map<String, ByteArray>): List<String> {
        val sst = files["xl/sharedStrings.xml"]?.let { text(it) } ?: return emptyList()
        return Regex("""<(?:\w+:)?si>(.*?)</(?:\w+:)?si>""", RegexOption.DOT_MATCHES_ALL).findAll(sst).map { si ->
            Regex("""<(?:\w+:)?t(?:\s[^>]*)?>(.*?)</(?:\w+:)?t>""", RegexOption.DOT_MATCHES_ALL).findAll(si.groupValues[1])
                .joinToString("") { unesc(it.groupValues[1]) }
        }.toList()
    }

    private fun unesc(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&amp;", "&")

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }

    /** Prefijo de espacio de nombres ("x:" o "") de una etiqueta en el XML. */
    private fun prefix(xml: String, tag: String) = Regex("""<(\w+:)?$tag\b""").find(xml)?.groupValues?.get(1).orEmpty()

    private fun firstRow(sheetXml: String): String {
        val p = prefix(sheetXml, "row")
        return Regex("""<${p}row\b[^>]*>.*?</${p}row>""", RegexOption.DOT_MATCHES_ALL).find(sheetXml)?.value
            ?: error("La plantilla no tiene cabecera")
    }

    private fun headersOf(row: String, shared: List<String>): List<String> {
        val p = prefix(row, "c")
        val cells = Regex("""<${p}c\b([^>]*?)(/>|>(.*?)</${p}c>)""", RegexOption.DOT_MATCHES_ALL).findAll(row)
        return cells.map { m ->
            val attrs = m.groupValues[1]
            val body = m.groupValues[3]
            val v = Regex("""<(?:\w+:)?v>(.*?)</(?:\w+:)?v>""", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)
            when (attr(attrs, "t")) {
                "s" -> shared.getOrNull(v?.toIntOrNull() ?: -1).orEmpty()
                "inlineStr" -> Regex("""<(?:\w+:)?t(?:\s[^>]*)?>(.*?)</(?:\w+:)?t>""", RegexOption.DOT_MATCHES_ALL)
                    .findAll(body).joinToString("") { unesc(it.groupValues[1]) }
                else -> unesc(v.orEmpty())
            }
        }.toList()
    }

    fun read(template: ByteArray): Template {
        val files = unzip(template)
        val sheet = text(files[dataSheetPath(files)]!!)
        return Template(headersOf(firstRow(sheet), sharedStrings(files)))
    }

    private fun colName(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; sb.insert(0, 'A' + r); n = (n - 1) / 26 }
        return sb.toString()
    }

    /** Índice de un estilo de fecha y hora en styles.xml (lo añade si no existe). */
    private fun dateStyle(files: MutableMap<String, ByteArray>): Int {
        val path = "xl/styles.xml"
        var xml = text(files[path] ?: return 0)
        val p = prefix(xml, "cellXfs")
        val m = Regex("""<(${p})cellXfs\b([^>]*)>(.*?)</${p}cellXfs>""", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return 0
        val xfs = Regex("""<(?:\w+:)?xf\b[^>]*?(?:/>|>.*?</(?:\w+:)?xf>)""", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[3]).toList()
        val idx = xfs.indexOfFirst { attr(it.value, "numFmtId") == "22" }
        if (idx >= 0) return idx
        val newXfs = m.groupValues[3] + """<${p}xf numFmtId="22" fontId="0" fillId="0" borderId="0" applyNumberFormat="1"/>"""
        val attrs = m.groupValues[2].replace(Regex("""\bcount="\d+""""), "count=\"${xfs.size + 1}\"")
        xml = xml.replaceRange(m.range, "<${p}cellXfs$attrs>$newXfs</${p}cellXfs>")
        files[path] = xml.toByteArray(Charsets.UTF_8)
        return xfs.size
    }

    /**
     * Devuelve la plantilla con estas filas. Cada fila es un mapa cabecera → valor
     * (String, Number, LocalDateTime o null); las cabeceras que no estén quedan vacías.
     */
    fun fill(template: ByteArray, rows: List<Map<String, Any?>>): ByteArray {
        val files = unzip(template)
        val sheetPath = dataSheetPath(files)
        var sheet = text(files[sheetPath]!!)
        val headers = headersOf(firstRow(sheet), sharedStrings(files))
        val dateXf = dateStyle(files)
        val p = Regex("""<(\w+:)?sheetData""").find(sheet)?.groupValues?.get(1).orEmpty()

        val sb = StringBuilder()
        fun cellStr(ref: String, s: String) =
            sb.append("<${p}c r=\"$ref\" t=\"inlineStr\"><${p}is><${p}t xml:space=\"preserve\">${esc(s)}</${p}t></${p}is></${p}c>")
        // Cabecera en texto en línea, para no depender de sharedStrings
        sb.append("<${p}row r=\"1\">")
        headers.forEachIndexed { i, h -> cellStr(colName(i) + "1", h) }
        sb.append("</${p}row>")
        rows.forEachIndexed { r, row ->
            val rn = r + 2
            sb.append("<${p}row r=\"$rn\">")
            headers.forEachIndexed { i, h ->
                val ref = colName(i) + rn
                when (val v = row[h]) {
                    null -> {}
                    is LocalDateTime -> sb.append("<${p}c r=\"$ref\" s=\"$dateXf\"><${p}v>${XlsxWriter.excelSerial(v)}</${p}v></${p}c>")
                    is Number -> sb.append("<${p}c r=\"$ref\"><${p}v>$v</${p}v></${p}c>")
                    else -> cellStr(ref, v.toString())
                }
            }
            sb.append("</${p}row>")
        }
        val lastRef = colName(headers.size - 1) + (rows.size + 1).coerceAtLeast(2)
        val sd = Regex("""<${p}sheetData\b[^>]*?(?:/>|>.*?</${p}sheetData>)""", RegexOption.DOT_MATCHES_ALL)
        sheet = sheet.replace(sd) { "<${p}sheetData>$sb</${p}sheetData>" }
        sheet = sheet.replace(Regex("""(<(?:\w+:)?dimension\b[^>]*\bref=")[^"]*""")) { it.groupValues[1] + "A1:$lastRef" }
        files[sheetPath] = sheet.toByteArray(Charsets.UTF_8)

        // Tabla de la hoja: ampliar su rango a las filas nuevas
        for (name in files.keys.toList().filter { it.startsWith("xl/tables/") && it.endsWith(".xml") }) {
            val t = text(files[name]!!).replace(Regex("""(<(?:\w+:)?(?:table|autoFilter)\b[^>]*?\bref=")[^"]*""")) {
                it.groupValues[1] + "A1:$lastRef"
            }
            files[name] = t.toByteArray(Charsets.UTF_8)
        }
        // Las filas de ejemplo de la plantilla no se conservan: sharedStrings se rehace solo
        // con los textos que usan las demás hojas (la hoja oculta), renumerados.
        files["xl/sharedStrings.xml"]?.let { sstBytes ->
            val old = sharedStrings(files)
            val sstXml = text(sstBytes)
            val pre = prefix(sstXml, "sst")
            val used = LinkedHashMap<Int, Int>()
            for (name in files.keys.toList().filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") && it != sheetPath }) {
                val xml = text(files[name]!!)
                val cp = prefix(xml, "c")
                val re = Regex("""(<${cp}c\b[^>]*\bt="s"[^>]*>\s*<${cp}v>)(\d+)(</${cp}v>)""")
                val newXml = re.replace(xml) { m ->
                    val idx = m.groupValues[2].toInt()
                    val n = used.getOrPut(idx) { used.size }
                    m.groupValues[1] + n + m.groupValues[3]
                }
                files[name] = newXml.toByteArray(Charsets.UTF_8)
            }
            val xmlns = if (pre.isEmpty()) "xmlns" else "xmlns:${pre.dropLast(1)}"
            val sb2 = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>")
            sb2.append("<${pre}sst $xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" count=\"${used.size}\" uniqueCount=\"${used.size}\">")
            for (idx in used.keys) sb2.append("<${pre}si><${pre}t xml:space=\"preserve\">${esc(old.getOrElse(idx) { "" })}</${pre}t></${pre}si>")
            sb2.append("</${pre}sst>")
            files["xl/sharedStrings.xml"] = sb2.toString().toByteArray(Charsets.UTF_8)
        }

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Convierte filas posicionales (en el orden de headers) a mapas cabecera → valor. */
    fun toMaps(headers: List<String>, rows: List<List<Any?>>): List<Map<String, Any?>> =
        rows.map { r -> headers.indices.associate { headers[it] to r.getOrNull(it) } }
}
