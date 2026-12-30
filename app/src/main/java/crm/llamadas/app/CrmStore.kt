package crm.llamadas.app

import android.content.Context
import crm.llamadas.core.Contact
import crm.llamadas.core.ContactMatcher
import crm.llamadas.core.ContactsParser
import crm.llamadas.core.CsvReader
import crm.llamadas.core.XlsxReader
import java.io.ByteArrayInputStream
import java.io.File

/** Excel de Contactos (personas) y de Clientes (empresas) importados, guardados en la app. */
class CrmStore(private val context: Context) {

    enum class Kind(val file: String, val label: String) {
        CONTACTS("contactos", "contactos"),
        COMPANIES("clientes", "clientes"),
    }

    class Loaded(val list: List<Contact>, val result: ContactsParser.Result?, val fileName: String?)

    private fun data(k: Kind) = File(context.filesDir, "${k.file}.bin")
    private fun name(k: Kind) = File(context.filesDir, "${k.file}.nombre")

    /** Lee y valida el Excel; si es correcto lo guarda. Lanza excepción con el motivo si no. */
    fun import(k: Kind, bytes: ByteArray, fileName: String): Loaded {
        val result = parse(k, bytes)
        data(k).writeBytes(bytes)
        name(k).writeText(fileName)
        return Loaded(result.contacts, result, fileName)
    }

    fun load(k: Kind): Loaded {
        val f = data(k)
        if (!f.exists()) return Loaded(emptyList(), null, null)
        return runCatching {
            val r = parse(k, f.readBytes())
            Loaded(r.contacts, r, name(k).takeIf { it.exists() }?.readText())
        }.getOrElse { Loaded(emptyList(), null, null) }
    }

    fun contacts() = load(Kind.CONTACTS).list
    fun companies() = load(Kind.COMPANIES).list

    /** Las personas tienen prioridad sobre las empresas si comparten número. */
    fun matcher() = ContactMatcher(contacts() + companies())

    private fun parse(k: Kind, bytes: ByteArray): ContactsParser.Result {
        val isZip = bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val rows = if (isZip) XlsxReader.read(ByteArrayInputStream(bytes)) else CsvReader.read(ByteArrayInputStream(bytes))
        return ContactsParser.parse(rows, companies = k == Kind.COMPANIES)
    }
}

/** Resúmenes dictados, guardados por la hora exacta de la llamada en el registro. */
class NotesStore(context: Context) {
    private val prefs = context.getSharedPreferences("notas", Context.MODE_PRIVATE)
    fun get(callDateMillis: Long): String? = prefs.getString(callDateMillis.toString(), null)
    fun put(callDateMillis: Long, note: String) {
        prefs.edit().putString(callDateMillis.toString(), note.trim()).apply()
    }
    fun count() = prefs.all.size
}
