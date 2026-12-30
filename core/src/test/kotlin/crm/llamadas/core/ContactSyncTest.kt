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

class CompaniesAndNotesTest {
    @Test fun companyNumbersAndNotes() {
        val companies = ContactsParser.parse(listOf(
            listOf("(No modificar) Cuenta", "Nombre de cuenta", "Teléfono principal", "Ciudad"),
            listOf("g1", "EMPRESA UNO", "+34 961 000 000", "Valencia"),
        ), companies = true).contacts
        assertEquals("EMPRESA UNO", companies.single().company)
        assertTrue(companies.single().isCompany)
        val persons = listOf(Contact("Marta Gil", listOf("600000001"), company = "EMPRESA UNO"))
        val m = ContactMatcher(persons + companies)
        val t = java.time.LocalDateTime.of(2026, 12, 30, 10, 0)
        val acts = ActivityBuilder.build(listOf(
            CallRecord("961000000", CallType.OUTGOING, t, 60, note = "Piden oferta para enero"),
            CallRecord("600000001", CallType.INCOMING, t.plusHours(1), 30),
        ), m)
        val rows = DynamicsPhoneCallSheet.rows(acts)
        assertEquals("EMPRESA UNO", rows[0][3]); assertEquals("EMPRESA UNO", rows[0][6])
        assertTrue((rows[0][11] as String).startsWith("Piden oferta para enero\n\n"))
        assertEquals("Marta Gil", rows[1][3]); assertEquals("EMPRESA UNO", rows[1][6])
    }
}

class ConversationSheetTest {
    @Test fun conversationRows() {
        val c = Contact("Marta Gil", listOf("600000001"), company = "EMPRESA UNO")
        val msgs = WhatsAppChatParser.parse("30/12/26, 9:00 - Marta Gil: Hola\n30/12/26, 9:05 - Yo: Buenas")
        val rows = DynamicsConversationSheet.rows(WhatsAppChatParser.toActivities(msgs, c, "Marta Gil"), "Jorge")
        assertEquals(11, rows[0].size)
        assertEquals("Conversación", rows[0][3])
        assertEquals("EMPRESA UNO", rows[0][5])
        assertEquals(java.time.LocalDateTime.of(2026, 12, 30, 9, 5), rows[0][8])
        assertEquals("Jorge", rows[0][10])
    }
}

class CombinedSheetTest {
    @Test fun callsAndConversationsTogether() {
        val c = Contact("Marta Gil", listOf("600000001"), company = "EMPRESA UNO")
        val t = java.time.LocalDateTime.of(2026, 12, 30, 9, 0)
        val call = ActivityBuilder.toActivity(CallRecord("600000001", CallType.OUTGOING, t, 150), c)
        val chat = WhatsAppChatParser.toActivities(
            WhatsAppChatParser.parse("30/12/26, 10:00 - Marta Gil: Hola\n30/12/26, 10:20 - Yo: Buenas"), c, "Marta Gil").single()
        val rows = DynamicsActivitiesSheet.rows(listOf(chat, call), "Jorge") { it === chat }
        assertEquals(16, rows[0].size)
        assertEquals("Llamada de teléfono", rows[0][3]); assertEquals("Conversación", rows[1][3])
        assertEquals(t.plusSeconds(150), rows[0][11])          // vencimiento = fin de la llamada
        assertEquals(3L, rows[0][12])
        assertEquals(null, rows[1][6]); assertEquals(null, rows[1][12])
        assertEquals(t.plusHours(1).plusMinutes(20), rows[1][11])
    }
}

class TemplateFillTest {
    @Test fun fillsTemplateByHeader() {
        val out = java.io.ByteArrayOutputStream()
        XlsxWriter.write(out, "Hoja", listOf("(No modificar) Id", "Asunto", "Fecha de inicio", "Duración"), listOf(listOf("x", "viejo", null, 1)))
        val tpl = out.toByteArray()
        assertEquals(listOf("(No modificar) Id", "Asunto", "Fecha de inicio", "Duración"), TemplateXlsx.read(tpl).headers)
        val t = java.time.LocalDateTime.of(2026, 12, 30, 9, 0)
        val filled = TemplateXlsx.fill(tpl, listOf(mapOf("Duración" to 5L, "Asunto" to "Hola & adiós", "Fecha de inicio" to t)))
        val rows = XlsxReader.read(java.io.ByteArrayInputStream(filled))
        assertEquals(2, rows.size)
        assertEquals(listOf("", "Hola & adiós", XlsxWriter.excelSerial(t), "5"), rows[1])
    }
}
