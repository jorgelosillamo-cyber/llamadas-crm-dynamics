package crm.llamadas.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContactSyncTest {
    private val ana = Contact("Ana López", listOf("+34 912 34 56 78", "600 11 22 33"), "ana@acme.es", "Acme SL",
        firstName = "Ana", lastName = "López", jobTitle = "Compras", phoneLabels = listOf("Teléfono del trabajo", "Teléfono móvil"))
    private val luis = Contact("Luis Pérez", listOf("912345678", "666554433"), "luis@acme.es", "Acme SL",
        phoneLabels = listOf("Teléfono del trabajo", "Teléfono móvil"))
    private val eva = Contact("Eva Ruiz", listOf("677000111"), null, "Beta SA")

    private fun pc(id: Long, name: String, phones: List<String>, emails: List<String> = emptyList(), company: String? = null) =
        PhoneContact(id, id * 10, "k$id", name, phones, emails, company)

    @Test fun crmWinsAndAddsMissingData() {
        val plan = ContactSync().plan(listOf(ana, luis, eva), listOf(
            pc(1, "Ana Acme", listOf("600112233")),             // por móvil propio
            pc(2, "Luis", listOf("+34666554433"), company = "Acme SL"),
            pc(3, "Pepe", listOf("611222333")),                  // no está en el CRM
        ))
        assertEquals(2, plan.updates.size)
        val a = plan.updates.first { it.crm == ana }
        assertTrue(a.changes.contains(ContactChange.SetName("Ana Acme", "Ana López", "Ana", "López")))
        assertTrue(a.changes.contains(ContactChange.AddPhone("+34 912 34 56 78", PhoneKind.WORK)))
        assertTrue(a.changes.contains(ContactChange.AddEmail("ana@acme.es")))
        assertTrue(a.changes.any { it is ContactChange.SetCompany })
        assertTrue(a.changes.none { it is ContactChange.AddPhone && it.number == "600 11 22 33" })
        assertEquals(listOf(eva), plan.creates.map { it.crm })
    }

    @Test fun sharedSwitchboardIsAmbiguousUnlessNameOrEmailMatches() {
        val plan = ContactSync().plan(listOf(ana, luis), listOf(
            pc(1, "Centralita Acme", listOf("912 34 56 78")),
            pc(2, "Luis Pérez", listOf("912345678")),
        ))
        assertEquals(1, plan.ambiguous.size)
        assertEquals("Centralita Acme", plan.ambiguous[0].phone.displayName)
        assertEquals(luis, plan.updates.single().crm)
        assertTrue(plan.creates.isEmpty())
    }

    @Test fun identicalContactIsUnchanged() {
        val c = Contact("Eva Ruiz", listOf("677000111"))
        val plan = ContactSync().plan(listOf(c), listOf(pc(1, "Eva Ruiz", listOf("677 000 111"))))
        assertEquals(1, plan.unchanged)
        assertTrue(plan.updates.isEmpty())
    }
}

class RealTemplateTest {
    // Misma estructura que la vista "Mis contactos activos" de Dynamics (datos inventados)
    private val rows = listOf(
        listOf("(No modificar) Contacto", "(No modificar) Suma de comprobación de fila", "(No modificar) Fecha de modificación",
            " Nombre completo", "Nombre de pila", "Segundo nombre", "Apellidos", "Cliente", "Teléfono Fijo",
            "Correo Electrónico 1", "Tipo de Cliente (Cliente) (Cliente)", "Tipo de Sector (Cliente) (Cliente)",
            "Información Comercial", "Idioma"),
        listOf("guid-1", "x", "2026-05-26", "Marta Gil", "Marta", "", "Gil", "EMPRESA UNO", "+34 600000001",
            "marta@uno.es", "Distribuidor", "-", "No permitir", "Castellano"),
        listOf("guid-2", "x", "2026-11-17", "Pablo ..", "Pablo", "", "..", "EMPRESA DOS", "+34 960000002",
            "", "Residencia", "Privado", "Permitir", "Castellano"),
        listOf("", "", "", "", "", "", "", "", "", "", "", "", "", ""),
    )

    @Test fun parsesDynamicsView() {
        val r = ContactsParser.parse(rows)
        assertEquals(listOf("Teléfono Fijo"), r.phoneColumns)
        assertEquals(2, r.contacts.size)
        val m = r.contacts[0]
        assertEquals("Marta Gil", m.fullName)
        assertEquals("Marta", m.firstName)
        assertEquals("EMPRESA UNO", m.company)
        assertEquals("marta@uno.es", m.email)
        assertEquals("guid-1", m.crmId)
        val p = r.contacts[1]
        assertEquals("Pablo", p.fullName)
        assertEquals(null, p.lastName)
        assertEquals(PhoneKind.WORK, ContactSync().kindOf(m.phoneLabels[0]))
    }
}
