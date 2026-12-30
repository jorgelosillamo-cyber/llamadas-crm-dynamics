package crm.llamadas.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CoreTest {
    private val n = PhoneNormalizer()

    @Test fun normalizesSpanishNumbers() {
        assertEquals("600112233", n.normalize("+34 600 11 22 33"))
        assertEquals("600112233", n.normalize("0034600112233"))
        assertEquals("600112233", n.normalize("34600112233"))
        assertEquals("600112233", n.normalize("600-112-233"))
        assertEquals("600112233", n.normalize("6.00112233E8"))
        assertEquals("600112233", n.normalize("600112233.0"))
        assertEquals("912345678", n.normalize("(91) 234 56 78"))
        assertEquals("+33612345678", n.normalize("+33 6 12 34 56 78"))
        assertNull(n.normalize("Privado"))
        assertNull(n.normalize(""))
    }

    private val dynamicsRows = listOf(
        listOf("(No modificar) Contacto", "(No modificar) Suma de comprobación de fila", "(No modificar) Fecha de modificación",
            "Nombre completo", "Nombre de la cuenta", "Teléfono del trabajo", "Teléfono móvil", "Correo electrónico", "Fax"),
        listOf("a1b2", "x", "01/01/2026", "Ana López", "Acme SL", "+34 912 34 56 78", "", "ana@acme.es", "910000000"),
        listOf("c3d4", "x", "01/01/2026", "Luis Pérez", "Beta SA", "", "666 55 44 33", "luis@beta.es", ""),
        listOf("e5f6", "x", "01/01/2026", "Sin Teléfono", "Beta SA", "", "", "", ""),
    )

    @Test fun parsesDynamicsExport() {
        val r = ContactsParser.parse(dynamicsRows)
        assertEquals(2, r.contacts.size)
        assertEquals("Nombre completo", r.nameColumn)
        assertEquals(listOf("Teléfono del trabajo", "Teléfono móvil"), r.phoneColumns)
        assertEquals("a1b2", r.contacts[0].crmId)
        assertEquals("Acme SL", r.contacts[0].company)
    }

    @Test fun matchesCallsAndBuildsRows() {
        val matcher = ContactMatcher(ContactsParser.parse(dynamicsRows).contacts)
        val t = LocalDateTime.of(2026, 12, 10, 9, 30)
        val calls = listOf(
            CallRecord("666554433", CallType.OUTGOING, t, 125),
            CallRecord("+34912345678", CallType.MISSED, t.plusHours(1), 0),
            CallRecord("611000000", CallType.INCOMING, t.plusHours(2), 60),
        )
        val acts = ActivityBuilder.build(calls, matcher)
        assertEquals(2, acts.size)
        assertEquals("Llamada saliente a Luis Pérez", acts[0].subject)
        assertEquals(3, acts[0].durationMinutes)
        val rows = DynamicsPhoneCallSheet.rows(acts)
        assertEquals(15, rows[0].size)
        assertEquals("Luis Pérez", rows[0][3])
        assertEquals("Beta SA", rows[0][6])
        assertEquals(t, rows[0][10])
        assertEquals("Llamada de teléfono", rows[0][13])
        assertEquals(3L, rows[0][14])
        assertEquals("Llamada perdida de Ana López", rows[1][5])
    }

    @Test fun excelDates() {
        assertEquals("46366.39583333", XlsxWriter.excelSerial(LocalDateTime.of(2026, 12, 10, 9, 30)))
    }

    @Test fun xlsxRoundTrip() {
        val out = ByteArrayOutputStream()
        XlsxWriter.write(out, "Contactos", dynamicsRows[0], dynamicsRows.drop(1) + listOf(listOf("z", "x", "y", "Número", "<&>", 600112233L)))
        val back = XlsxReader.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(dynamicsRows[0], back[0])
        assertEquals("Ana López", back[1][3])
        assertEquals("<&>", back[4][4])
        assertEquals("600112233", back[4][5])
    }

    @Test fun csv() {
        val csv = "Nombre;Apellidos;Móvil\n\"Ana\";López;600 11 22 33\r\nLuis;\"Pérez; Jr\";\n"
        val rows = CsvReader.read(ByteArrayInputStream(csv.toByteArray()))
        assertEquals(listOf("Luis", "Pérez; Jr", ""), rows[2])
        val r = ContactsParser.parse(rows)
        assertEquals("Ana López", r.contacts.single().fullName)
    }
}

class WhatsAppTest {
    private val chat = """
        10/12/26, 9:30 - Los mensajes y las llamadas están cifrados de extremo a extremo.
        10/12/26, 9:31 - Jorge: Hola Ana, ¿te envío la oferta?
        10/12/26, 9:40 - Ana López: Sí, por favor
        que sea antes del viernes
        11/12/26, 18:05 - Ana López: Recibida, gracias
    """.trimIndent()

    @Test fun parsesExportAndGroupsByDay() {
        val msgs = WhatsAppChatParser.parse(chat)
        assertEquals(3, msgs.size)
        assertEquals("Hola", WhatsAppChatParser.parse("10/12/26, 9:00 - Ana: Hola\n10/12/26, 9:01 - Ana cambió su número de teléfono").single().text)
        assertEquals("Sí, por favor\nque sea antes del viernes", msgs[1].text)
        val name = WhatsAppChatParser.nameFromFileName("Chat de WhatsApp con Ana López.txt")
        assertEquals("Ana López", name)
        val contacts = listOf(Contact("Ana Lopez", listOf("600112233")))
        val c = WhatsAppChatParser.findContact(listOf(name!!), contacts, ContactMatcher(contacts))!!
        val sender = WhatsAppChatParser.guessContactSender(msgs, name)!!
        val acts = WhatsAppChatParser.toActivities(msgs, c, sender)
        assertEquals(2, acts.size)
        assertEquals(true, acts[0].outgoing)
        assertEquals(false, acts[1].outgoing)
        assertEquals("WhatsApp con Ana Lopez", acts[0].subject)
    }

    @Test fun iosFormat() {
        val msgs = WhatsAppChatParser.parse("[10/12/26, 9:30:15 PM] Ana: hola")
        assertEquals(21, msgs.single().time.hour)
    }
}
