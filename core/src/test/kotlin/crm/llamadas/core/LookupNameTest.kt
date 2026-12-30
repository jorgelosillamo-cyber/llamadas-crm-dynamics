package crm.llamadas.core

import kotlin.test.Test
import kotlin.test.assertEquals

class LookupNameTest {
    @Test
    fun usesExactCrmNameAndCompanyWhenDuplicated() {
        val rows = listOf(
            listOf("Nombre completo", "Nombre de pila", "Apellidos", "Cliente", "Teléfono Fijo"),
            listOf("Ana ..", "Ana", "..", "Empresa Uno", "911111111"),
            listOf("Luis Pérez", "Luis", "Pérez", "Empresa Dos", "922222222"),
            listOf("Ana ..", "Ana", "..", "Empresa Tres", "933333333"),
        )
        val c = ContactsParser.parse(rows).contacts
        assertEquals("Ana", c[0].fullName)
        assertEquals("Empresa Uno", lookupName(c[0]))
        assertEquals("Luis Pérez", lookupName(c[1]))
        val single = ContactsParser.parse(rows.take(2)).contacts
        assertEquals("Ana ..", lookupName(single[0]))
    }
}
