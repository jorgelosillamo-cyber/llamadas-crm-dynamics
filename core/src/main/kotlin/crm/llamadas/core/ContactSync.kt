package crm.llamadas.core

import java.text.Normalizer

/** Contacto tal como está en la agenda del teléfono (un "raw contact" de Android). */
data class PhoneContact(
    val contactId: Long,
    val rawContactId: Long,
    val lookupKey: String,
    val displayName: String,
    val phones: List<String>,
    val emails: List<String>,
    val company: String? = null,
    val jobTitle: String? = null,
)

enum class PhoneKind { MOBILE, WORK, HOME, OTHER }

sealed class ContactChange {
    data class SetName(val old: String, val new: String, val first: String?, val last: String?) : ContactChange()
    data class SetCompany(val oldCompany: String?, val newCompany: String?, val oldTitle: String?, val newTitle: String?) : ContactChange()
    data class AddPhone(val number: String, val kind: PhoneKind) : ContactChange()
    data class AddEmail(val email: String) : ContactChange()
}

sealed class SyncAction {
    abstract val crm: Contact

    /** Contacto del teléfono que coincide con uno del CRM: se actualiza con los datos del CRM. */
    data class Update(override val crm: Contact, val phone: PhoneContact, val changes: List<ContactChange>) : SyncAction()

    /** Contacto del CRM que no está en el teléfono. */
    data class Create(override val crm: Contact) : SyncAction()

    /** Contacto del teléfono que coincide con varios del CRM (p. ej. centralita compartida): no se toca. */
    data class Ambiguous(override val crm: Contact, val phone: PhoneContact, val others: List<Contact>) : SyncAction()
}

data class SyncPlan(
    val updates: List<SyncAction.Update>,
    val creates: List<SyncAction.Create>,
    val ambiguous: List<SyncAction.Ambiguous>,
    /** Contactos del CRM que ya están en el teléfono con los mismos datos. */
    val unchanged: Int,
)

/**
 * Coteja los contactos del CRM con la agenda del teléfono. El CRM tiene prioridad:
 * si el nombre, la empresa o el cargo no coinciden se cambian por los del CRM, y los
 * teléfonos y correos del CRM que falten se añaden. Nunca se borra nada del teléfono.
 */
class ContactSync(private val normalizer: PhoneNormalizer = PhoneNormalizer()) {

    private fun key(s: String?) = Normalizer.normalize(s.orEmpty(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").lowercase().replace(Regex("\\s+"), " ").trim()

    private fun phoneKeys(n: String): List<String> {
        val norm = normalizer.normalize(n) ?: return emptyList()
        return listOfNotNull(norm, normalizer.tailKey(norm)?.let { "t:$it" })
    }

    fun plan(crmContacts: List<Contact>, phoneContacts: List<PhoneContact>): SyncPlan {
        // Índices del CRM por teléfono y correo
        val crmByPhone = HashMap<String, MutableSet<Contact>>()
        val crmByEmail = HashMap<String, MutableSet<Contact>>()
        for (c in crmContacts) {
            for (p in c.phones) for (k in phoneKeys(p)) crmByPhone.getOrPut(k) { LinkedHashSet() }.add(c)
            c.email?.let { crmByEmail.getOrPut(key(it)) { LinkedHashSet() }.add(c) }
        }

        val matched = HashSet<Contact>()
        val updates = ArrayList<SyncAction.Update>()
        val ambiguous = ArrayList<SyncAction.Ambiguous>()
        var unchanged = 0

        for (pc in phoneContacts) {
            val candidates = LinkedHashSet<Contact>()
            for (p in pc.phones) for (k in phoneKeys(p)) crmByPhone[k]?.let { candidates.addAll(it) }
            for (e in pc.emails) crmByEmail[key(e)]?.let { candidates.addAll(it) }
            if (candidates.isEmpty()) continue

            val chosen = if (candidates.size == 1) candidates.first() else disambiguate(pc, candidates)
            if (chosen == null) {
                // Varios contactos del CRM comparten número (centralita): no adivinamos
                candidates.forEach { matched.add(it) }
                ambiguous.add(SyncAction.Ambiguous(candidates.first(), pc, candidates.drop(1)))
                continue
            }
            matched.add(chosen)
            val changes = diff(chosen, pc)
            if (changes.isEmpty()) unchanged++ else updates.add(SyncAction.Update(chosen, pc, changes))
        }

        // Un mismo contacto del CRM puede estar repetido en el teléfono: se actualizan todos
        val creates = crmContacts.filter { it !in matched }.map { SyncAction.Create(it) }
        return SyncPlan(updates, creates, ambiguous, unchanged)
    }

    /** Entre varios candidatos, se queda con el que tiene el mismo correo o el mismo nombre. */
    private fun disambiguate(pc: PhoneContact, candidates: Collection<Contact>): Contact? {
        val emails = pc.emails.map { key(it) }.toSet()
        candidates.filter { it.email != null && key(it.email) in emails }.singleOrNull()?.let { return it }
        candidates.filter { key(it.fullName) == key(pc.displayName) }.singleOrNull()?.let { return it }
        // Teléfono propio (móvil) frente a centralita: si solo uno coincide por un número que no comparte, ese
        val byOwnNumber = candidates.filter { c ->
            c.phones.any { p ->
                val n = normalizer.normalize(p)
                n != null && pc.phones.any { normalizer.normalize(it) == n } &&
                    candidates.count { o -> o.phones.any { normalizer.normalize(it) == n } } == 1
            }
        }
        return byOwnNumber.singleOrNull()
    }

    fun diff(crm: Contact, pc: PhoneContact): List<ContactChange> {
        val out = ArrayList<ContactChange>()
        val crmName = crm.fullName.trim()
        if (crmName.isNotEmpty() && crmName != pc.displayName.trim() && crm.phones.none { it.trim() == crmName }) {
            out.add(ContactChange.SetName(pc.displayName, crmName, crm.firstName, crm.lastName))
        }
        val companyDiffers = crm.company != null && crm.company != pc.company
        val titleDiffers = crm.jobTitle != null && crm.jobTitle != pc.jobTitle
        if (companyDiffers || titleDiffers) {
            out.add(ContactChange.SetCompany(
                pc.company, crm.company ?: pc.company, pc.jobTitle, crm.jobTitle ?: pc.jobTitle,
            ))
        }
        val have = pc.phones.mapNotNull { normalizer.normalize(it) }.toSet()
        val added = HashSet<String>()
        crm.phones.forEachIndexed { i, p ->
            val n = normalizer.normalize(p) ?: return@forEachIndexed
            if (n !in have && added.add(n)) out.add(ContactChange.AddPhone(p.trim(), kindOf(crm.phoneLabels.getOrNull(i))))
        }
        crm.email?.let { e ->
            if (pc.emails.none { key(it) == key(e) }) out.add(ContactChange.AddEmail(e.trim()))
        }
        return out
    }

    fun kindOf(label: String?): PhoneKind {
        val k = key(label)
        return when {
            k.contains("movil") || k.contains("mobile") || k.contains("celular") -> PhoneKind.MOBILE
            k.contains("trabajo") || k.contains("fijo") || k.contains("empresa") || k.contains("business") || k.contains("oficina") -> PhoneKind.WORK
            k.contains("casa") || k.contains("particular") || k.contains("home") -> PhoneKind.HOME
            else -> PhoneKind.OTHER
        }
    }

    companion object {
        fun describe(change: ContactChange): String = when (change) {
            is ContactChange.SetName -> "nombre «${change.old}» → «${change.new}»"
            is ContactChange.SetCompany -> listOfNotNull(
                if (change.oldCompany != change.newCompany) "empresa «${change.oldCompany ?: ""}» → «${change.newCompany ?: ""}»" else null,
                if (change.oldTitle != change.newTitle) "cargo «${change.oldTitle ?: ""}» → «${change.newTitle ?: ""}»" else null,
            ).joinToString(", ")
            is ContactChange.AddPhone -> "+ tel. ${change.number}"
            is ContactChange.AddEmail -> "+ correo ${change.email}"
        }
    }
}
