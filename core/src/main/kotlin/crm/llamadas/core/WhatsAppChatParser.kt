package crm.llamadas.core

import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Lee un chat exportado desde WhatsApp ("Más › Exportar chat", archivo .txt)
 * y genera una actividad por cada día de conversación.
 */
object WhatsAppChatParser {

    data class Message(val time: LocalDateTime, val sender: String, val text: String)

    // Android: "10/12/26, 9:30 - Ana: hola"   iOS: "[10/12/26, 9:30:15] Ana: hola"
    private val line = Regex(
        """^‎?\[?(\d{1,2})[/.-](\d{1,2})[/.-](\d{2,4}),?\s+(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([aApP]\.?\s?[mM]\.?)?\]?\s*(?:-\s*)?([^:]+?):\s(.*)$"""
    )

    private val systemLine = Regex("""^\u200E?\[?\d{1,2}[/.-]\d{1,2}[/.-]\d{2,4},?\s+\d{1,2}:\d{2}""")

    fun parse(text: String): List<Message> {
        val out = ArrayList<Message>()
        for (raw in text.removePrefix("﻿").lines()) {
            val l = raw.replace(' ', ' ').replace(' ', ' ')
            val m = line.find(l)
            // Línea de sistema con fecha pero sin remitente ("… cambió el asunto", cifrado…): se ignora
            if (m == null && systemLine.containsMatchIn(l)) continue
            if (m == null) {
                // Continuación de un mensaje de varias líneas
                if (out.isNotEmpty() && l.isNotBlank()) {
                    val last = out.removeAt(out.size - 1)
                    out.add(last.copy(text = last.text + "\n" + l))
                }
                continue
            }
            val g = m.groupValues
            var year = g[3].toInt(); if (year < 100) year += 2000
            var hour = g[4].toInt()
            val ampm = g[7].lowercase()
            if (ampm.startsWith("p") && hour < 12) hour += 12
            if (ampm.startsWith("a") && hour == 12) hour = 0
            val date = runCatching { LocalDate.of(year, g[2].toInt(), g[1].toInt()) }.getOrNull() ?: continue
            val time = LocalDateTime.of(date, LocalTime.of(hour, g[5].toInt(), g[6].ifEmpty { "0" }.toInt()))
            out.add(Message(time, g[8].trim().removePrefix("‎"), g[9].trim()))
        }
        return out
    }

    /** Nombre del contacto a partir del nombre del archivo ("Chat de WhatsApp con Ana López.txt"). */
    fun nameFromFileName(fileName: String): String? =
        Regex("""(?i)(?:chat de whatsapp con|whatsapp chat with|whatsapp chat -)\s*(.+?)(?:\.txt|\.zip)?$""")
            .find(fileName.trim())?.groupValues?.get(1)?.trim()

    private fun key(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}"), "").lowercase().replace(Regex("\\s+"), " ").trim()

    /** Busca el contacto por número (si el remitente es un número) o por nombre. */
    fun findContact(candidates: List<String>, contacts: List<Contact>, matcher: ContactMatcher): Contact? {
        for (c in candidates) {
            matcher.find(c)?.let { if (c.count { ch -> ch.isDigit() } >= 9) return it }
            val k = key(c)
            contacts.firstOrNull { key(it.fullName) == k }?.let { return it }
        }
        return null
    }

    /**
     * Una actividad por día. `contactSender` es el nombre con el que aparece el
     * contacto en el chat; el resto de remitentes se consideran "yo".
     */
    fun toActivities(messages: List<Message>, contact: Contact, contactSender: String): List<PhoneCallActivity> =
        messages.groupBy { it.time.toLocalDate() }.toSortedMap().map { (_, msgs) ->
            val first = msgs.first()
            val outgoing = first.sender != contactSender
            val transcript = msgs.joinToString("\n") {
                val who = if (it.sender == contactSender) contact.fullName else "Yo"
                "%02d:%02d %s: %s".format(it.time.hour, it.time.minute, who, it.text)
            }
            val header = "Conversación de WhatsApp (${msgs.size} mensajes).\n"
            PhoneCallActivity(
                subject = "WhatsApp con ${contact.fullName}",
                phoneNumber = contact.phones.firstOrNull().orEmpty(),
                outgoing = outgoing,
                regarding = contact.fullName,
                durationMinutes = 0,
                start = first.time,
                end = msgs.last().time,
                description = (header + transcript).let { if (it.length > 2000) it.take(1990) + "\n[...]" else it },
                contact = contact,
            )
        }

    /** Remitente que corresponde al contacto: el que no es "yo" (el más parecido al nombre del archivo). */
    fun guessContactSender(messages: List<Message>, chatName: String?): String? {
        val senders = messages.map { it.sender }.distinct()
        if (chatName != null) senders.firstOrNull { key(it) == key(chatName) }?.let { return it }
        return senders.firstOrNull()
    }
}
