package crm.llamadas.app

import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import crm.llamadas.core.Contact
import crm.llamadas.core.ContactChange
import crm.llamadas.core.PhoneContact
import crm.llamadas.core.PhoneKind
import crm.llamadas.core.SyncAction
import java.io.File

/** Lee y modifica la agenda del teléfono (ContactsContract). */
class PhoneContactsRepo(private val cr: ContentResolver) {

    /** Cuenta donde se crearán los contactos nuevos (la de Google más usada, o la local). */
    var targetAccount: Pair<String?, String?> = null to null
        private set

    private fun isMessengerAccount(type: String?): Boolean {
        val t = type.orEmpty().lowercase()
        return listOf("whatsapp", "telegram", "signal", "viber", "skype", "duo", "meet").any { t.contains(it) }
    }

    private class Raw(val id: Long, val accountType: String?, val accountName: String?) {
        val phones = ArrayList<String>()
        val emails = ArrayList<String>()
        var company: String? = null
        var title: String? = null
    }

    fun readAll(): List<PhoneContact> {
        val cols = arrayOf(
            Data.CONTACT_ID, Data.RAW_CONTACT_ID, Data.LOOKUP_KEY, Data.DISPLAY_NAME, Data.MIMETYPE,
            Data.DATA1, Data.DATA4, RawContacts.ACCOUNT_TYPE, RawContacts.ACCOUNT_NAME,
        )
        val sel = "${Data.MIMETYPE} IN (?,?,?)"
        val args = arrayOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE, Organization.CONTENT_ITEM_TYPE)

        class Agg(val contactId: Long, val lookup: String, val name: String) {
            val raws = LinkedHashMap<Long, Raw>()
        }
        val contacts = LinkedHashMap<Long, Agg>()
        val googleAccounts = HashMap<String, Int>()

        cr.query(Data.CONTENT_URI, cols, sel, args, null)?.use { c ->
            while (c.moveToNext()) {
                val contactId = c.getLong(0)
                val rawId = c.getLong(1)
                val accType = c.getString(7)
                val accName = c.getString(8)
                val agg = contacts.getOrPut(contactId) { Agg(contactId, c.getString(2).orEmpty(), c.getString(3).orEmpty()) }
                val raw = agg.raws.getOrPut(rawId) { Raw(rawId, accType, accName) }
                if (accType == "com.google" && accName != null) googleAccounts.merge(accName, 1, Int::plus)
                val value = c.getString(5)?.trim().orEmpty()
                when (c.getString(4)) {
                    Phone.CONTENT_ITEM_TYPE -> if (value.isNotEmpty()) raw.phones.add(value)
                    Email.CONTENT_ITEM_TYPE -> if (value.isNotEmpty()) raw.emails.add(value)
                    Organization.CONTENT_ITEM_TYPE -> {
                        raw.company = value.ifEmpty { null }
                        raw.title = c.getString(6)?.trim()?.ifEmpty { null }
                    }
                }
            }
        }
        targetAccount = googleAccounts.maxByOrNull { it.value }?.let { "com.google" to it.key } ?: (null to null)

        return contacts.values.mapNotNull { agg ->
            // Se edita la ficha de Google si la hay; nunca la de WhatsApp/Telegram
            val editable = agg.raws.values.filterNot { isMessengerAccount(it.accountType) }
            val target = editable.firstOrNull { it.accountType == "com.google" } ?: editable.firstOrNull() ?: return@mapNotNull null
            val all = agg.raws.values
            PhoneContact(
                contactId = agg.contactId,
                rawContactId = target.id,
                lookupKey = agg.lookup,
                displayName = agg.name,
                phones = all.flatMap { it.phones }.distinct(),
                emails = all.flatMap { it.emails }.distinct(),
                company = target.company ?: all.firstNotNullOfOrNull { it.company },
                jobTitle = target.title ?: all.firstNotNullOfOrNull { it.title },
            )
        }
    }

    /** Guarda en un .vcf la ficha actual de los contactos que se van a modificar. */
    fun backup(contacts: List<PhoneContact>, file: File): Int {
        val keys = contacts.map { it.lookupKey }.filter { it.isNotEmpty() }.distinct()
        if (keys.isEmpty()) return 0
        file.parentFile?.mkdirs()
        file.outputStream().use { out ->
            // En bloques para no pasar del tamaño máximo de una URI
            for (chunk in keys.chunked(100)) {
                val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_MULTI_VCARD_URI, Uri.encode(chunk.joinToString(":")))
                cr.openAssetFileDescriptor(uri, "r")?.use { fd -> fd.createInputStream().use { it.copyTo(out) } }
            }
        }
        return keys.size
    }

    /** Aplica las acciones y devuelve cuántas se aplicaron. */
    fun apply(actions: List<SyncAction>, progress: (Int) -> Unit = {}): Int {
        var done = 0
        val ops = ArrayList<ContentProviderOperation>()
        fun flush() {
            if (ops.isNotEmpty()) {
                cr.applyBatch(ContactsContract.AUTHORITY, ops)
                ops.clear()
            }
        }
        for (a in actions) {
            when (a) {
                is SyncAction.Update -> addUpdateOps(ops, a.phone.rawContactId, a.changes)
                is SyncAction.Create -> addCreateOps(ops, a.crm)
                is SyncAction.Ambiguous -> continue
            }
            done++
            if (ops.size > 300) { flush(); progress(done) }
        }
        flush()
        progress(done)
        return done
    }

    private fun phoneType(k: PhoneKind) = when (k) {
        PhoneKind.MOBILE -> Phone.TYPE_MOBILE
        PhoneKind.WORK -> Phone.TYPE_WORK
        PhoneKind.HOME -> Phone.TYPE_HOME
        PhoneKind.OTHER -> Phone.TYPE_OTHER
    }

    private fun insertData(rawId: Long) = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValue(Data.RAW_CONTACT_ID, rawId)

    private fun deleteKind(rawId: Long, mime: String) = ContentProviderOperation.newDelete(Data.CONTENT_URI)
        .withSelection("${Data.RAW_CONTACT_ID}=? AND ${Data.MIMETYPE}=?", arrayOf(rawId.toString(), mime))
        .build()

    private fun addUpdateOps(ops: MutableList<ContentProviderOperation>, rawId: Long, changes: List<ContactChange>) {
        for (ch in changes) when (ch) {
            is ContactChange.SetName -> {
                ops.add(deleteKind(rawId, StructuredName.CONTENT_ITEM_TYPE))
                ops.add(nameValues(insertData(rawId), ch.new, ch.first, ch.last)
                    .withValue(Data.IS_PRIMARY, 1).withValue(Data.IS_SUPER_PRIMARY, 1).build())
            }
            is ContactChange.SetCompany -> {
                ops.add(deleteKind(rawId, Organization.CONTENT_ITEM_TYPE))
                ops.add(insertData(rawId).withValue(Data.MIMETYPE, Organization.CONTENT_ITEM_TYPE)
                    .withValue(Organization.COMPANY, ch.newCompany).withValue(Organization.TITLE, ch.newTitle)
                    .withValue(Organization.TYPE, Organization.TYPE_WORK).build())
            }
            is ContactChange.AddPhone -> ops.add(insertData(rawId).withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, ch.number).withValue(Phone.TYPE, phoneType(ch.kind)).build())
            is ContactChange.AddEmail -> ops.add(insertData(rawId).withValue(Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
                .withValue(Email.ADDRESS, ch.email).withValue(Email.TYPE, Email.TYPE_WORK).build())
        }
    }

    private fun nameValues(b: ContentProviderOperation.Builder, full: String, first: String?, last: String?): ContentProviderOperation.Builder {
        b.withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME, full)
        if (first != null || last != null) {
            b.withValue(StructuredName.GIVEN_NAME, first).withValue(StructuredName.FAMILY_NAME, last)
        }
        return b
    }

    private fun addCreateOps(ops: MutableList<ContentProviderOperation>, c: Contact) {
        val idx = ops.size
        ops.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
            .withValue(RawContacts.ACCOUNT_TYPE, targetAccount.first)
            .withValue(RawContacts.ACCOUNT_NAME, targetAccount.second)
            .build())
        fun data() = ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID, idx)
        ops.add(nameValues(data(), c.fullName, c.firstName, c.lastName).build())
        c.phones.forEachIndexed { i, p ->
            val kind = crm.llamadas.core.ContactSync().kindOf(c.phoneLabels.getOrNull(i))
            ops.add(data().withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER, p).withValue(Phone.TYPE, phoneType(kind)).build())
        }
        c.email?.let {
            ops.add(data().withValue(Data.MIMETYPE, Email.CONTENT_ITEM_TYPE)
                .withValue(Email.ADDRESS, it).withValue(Email.TYPE, Email.TYPE_WORK).build())
        }
        if (c.company != null || c.jobTitle != null) {
            ops.add(data().withValue(Data.MIMETYPE, Organization.CONTENT_ITEM_TYPE)
                .withValue(Organization.COMPANY, c.company).withValue(Organization.TITLE, c.jobTitle)
                .withValue(Organization.TYPE, Organization.TYPE_WORK).build())
        }
    }
}
