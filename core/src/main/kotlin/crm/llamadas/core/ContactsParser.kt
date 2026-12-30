package crm.llamadas.core

import java.text.Normalizer

/**
 * Convierte las filas del Excel exportado desde Dynamics (o cualquier Excel/CSV
 * con cabeceras) en contactos. Detecta las columnas por su nombre.
 */
object ContactsParser {

    data class Result(val contacts: List<Contact>, val nameColumn: String?, val phoneColumns: List<String>)

    private fun key(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").lowercase().trim()

    private val phoneWords = listOf("telefono", "movil", "phone", "mobile", "celular", "tel.", "tlf", "whatsapp")
    private val excludeWords = listOf("fax", "no modificar", "do not modify", "preferido", "preferred", "contactar", "allow")

    /** companies = true para el Excel de Clientes (empresas). */
    fun parse(rows: List<List<String>>, companies: Boolean = false): Result {
        // La cabecera es la primera fila (de las 10 primeras) que tenga alguna columna de teléfono
        val headerIdx = rows.take(10).indexOfFirst { r -> r.any { isPhoneHeader(it) } }
        require(headerIdx >= 0) { "No encuentro ninguna columna de teléfono o móvil en el Excel" }
        val header = rows[headerIdx].map { key(it) }

        val phoneCols = header.indices.filter { isPhoneHeader(rows[headerIdx][it]) }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> header.indexOfFirst { it == n }.takeIf { it >= 0 } }
        fun colContains(vararg names: String) = names.firstNotNullOfOrNull { n ->
            header.indexOfFirst { it.contains(n) && !it.contains("no modificar") }.takeIf { it >= 0 }
        }

        val first = col("nombre", "nombre de pila", "first name")
        val last = col("apellidos", "apellido", "last name")
        // "Nombre" solo vale como nombre completo si no hay columna de apellidos
        val fullName = if (companies) {
            col("nombre de cuenta", "nombre de la cuenta", "nombre del cliente", "cliente", "nombre", "name",
                "empresa", "account name", "razon social")
        } else {
            col("nombre completo", "full name", "nombre y apellidos", "contacto")
                ?: if (last == null) col("name", "nombre") else null
        }
        val email = colContains("correo electronico", "email", "e-mail", "correo")
        val company = col("nombre de la cuenta", "cuenta", "cliente", "empresa", "compania", "company name", "account name", "company")
        val title = col("puesto", "cargo", "puesto de trabajo", "job title", "title")
        val id = header.indexOfFirst { it.startsWith("(no modificar)") && listOf("contacto", "contact", "cuenta", "account", "cliente").any { e -> it.endsWith(e) } }
            .takeIf { it >= 0 }

        val contacts: List<Contact> = rows.drop(headerIdx + 1).mapNotNull { r ->
            // Dynamics a veces lleva "." o ".." como relleno en campos obligatorios
            fun cell(i: Int?) = i?.let { r.getOrNull(it) }?.trim().orEmpty()
                .let { if (it.all { ch -> ch == '.' || ch == '-' || ch == ' ' }) "" else it }
            val name = cell(fullName).replace(Regex("(\\s+[.\\-]+)+$"), "").trim().ifEmpty { listOf(cell(first), cell(last)).filter { it.isNotEmpty() }.joinToString(" ") }
            val phoneCells = phoneCols.map { rows[headerIdx][it] to cell(it) }.filter { it.second.isNotEmpty() }
            val phones = phoneCells.map { it.second }
            if (phones.isEmpty()) return@mapNotNull null
            Contact(
                fullName = name.ifEmpty { phones.first() },
                phones = phones,
                email = cell(email).ifEmpty { null },
                company = cell(company).ifEmpty { null },
                crmId = cell(id).ifEmpty { null },
                firstName = cell(first).ifEmpty { null },
                lastName = cell(last).ifEmpty { null },
                jobTitle = cell(title).ifEmpty { null },
                phoneLabels = phoneCells.map { it.first },
                isCompany = companies,
                crmName = r.getOrNull(fullName ?: -1)?.trim()?.ifEmpty { null },
            ).let { if (companies) it.copy(company = it.fullName, firstName = null, lastName = null) else it }
        }
        // Nombres repetidos en el CRM: la importación no puede resolver el registro por nombre
        val counts = contacts.groupingBy { (it.crmName ?: it.fullName).lowercase() }.eachCount()
        val marked = contacts.map { c -> if (counts[(c.crmName ?: c.fullName).lowercase()]!! > 1) c.copy(crmNameUnique = false) else c }
        return Result(marked, fullName?.let { rows[headerIdx][it] }, phoneCols.map { rows[headerIdx][it] })
    }

    private fun isPhoneHeader(h: String): Boolean {
        val k = key(h)
        return phoneWords.any { k.contains(it) } && excludeWords.none { k.contains(it) }
    }
}
