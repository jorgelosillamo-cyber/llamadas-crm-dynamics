package crm.llamadas.core

import java.time.LocalDateTime
import kotlin.math.ceil

object ActivityBuilder {

    fun build(calls: List<CallRecord>, matcher: ContactMatcher): List<PhoneCallActivity> =
        calls.sortedBy { it.start }.mapNotNull { call ->
            val contact = matcher.find(call.number) ?: return@mapNotNull null
            toActivity(call, contact)
        }

    fun toActivity(call: CallRecord, contact: Contact): PhoneCallActivity {
        val prefix = if (call.source == "Teléfono") "Llamada" else "Llamada ${call.source}"
        val (subject, outgoing, desc) = when (call.type) {
            CallType.OUTGOING -> Triple("$prefix saliente a ${contact.fullName}", true, "$prefix saliente")
            CallType.INCOMING -> Triple("$prefix entrante de ${contact.fullName}", false, "$prefix entrante")
            CallType.MISSED -> Triple("$prefix perdida de ${contact.fullName}", false, "$prefix perdida (no contestada)")
            CallType.REJECTED -> Triple("$prefix rechazada de ${contact.fullName}", false, "$prefix rechazada")
            CallType.OTHER -> Triple("$prefix con ${contact.fullName}", false, prefix)
        }
        val minutes = if (call.durationSeconds <= 0) 0 else ceil(call.durationSeconds / 60.0).toLong()
        return PhoneCallActivity(
            subject = subject,
            phoneNumber = call.number,
            outgoing = outgoing,
            regarding = contact.fullName,
            durationMinutes = minutes,
            start = call.start,
            end = call.start.plusSeconds(call.durationSeconds.coerceAtLeast(0)),
            description = listOfNotNull(
                call.note?.trim()?.takeIf { it.isNotEmpty() },
                "$desc. Duración: ${formatDuration(call.durationSeconds)}. Registrada desde el móvil.",
            ).joinToString("\n\n"),
            contact = contact,
        )
    }

    private fun formatDuration(s: Long): String = "%d:%02d".format(s / 60, s % 60)
}

/**
 * Columnas del Excel de salida: las mismas, y en el mismo orden, que la vista
 * "Mis llamadas de teléfono" exportada de Dynamics 365. Las tres primeras van vacías
 * para que Dynamics cree registros nuevos.
 */
object DynamicsPhoneCallSheet {
    val headers = listOf(
        "(No modificar) Llamada de teléfono",
        "(No modificar) Suma de comprobación de fila",
        "(No modificar) Fecha de modificación",
        "Llamada a",
        "Número de teléfono",
        "Asunto",
        "Referente a",
        "Prioridad",
        "Fecha vencimiento",
        "Autor",
        "Comienzo real",
        "Descripción",
        "Fecha de inicio",
        "Tipo de actividad",
        "Duración",
    )

    /** Las fechas se devuelven como LocalDateTime para que el Excel las guarde como fecha real. */
    fun rows(activities: List<PhoneCallActivity>, author: String = ""): List<List<Any?>> =
        activities.map { a ->
            listOf(
                null, null, null,
                lookupName(a.contact),
                a.phoneNumber,
                a.subject.take(200),
                a.contact.company?.takeIf { it.isNotBlank() } ?: lookupName(a.contact),
                "Normal",
                a.end,
                author.ifBlank { null },
                a.start,
                a.description.take(3700),
                a.start,
                "Llamada de teléfono",
                a.durationMinutes,
            )
        }
}

/**
 * Excel de chats de WhatsApp con las columnas de la vista "Mis actividades" de Dynamics,
 * con Tipo de actividad "Conversación".
 */
object DynamicsConversationSheet {
    val headers = listOf(
        "(No modificar) Actividad",
        "(No modificar) Suma de comprobación de fila",
        "(No modificar) Última actualización",
        "Tipo de actividad",
        "Asunto",
        "Referente a",
        "Prioridad",
        "Fecha de inicio",
        "Fecha de vencimiento",
        "Descripción",
        "Propietario",
    )

    fun rows(activities: List<PhoneCallActivity>, owner: String = ""): List<List<Any?>> =
        activities.map { a ->
            listOf(
                null, null, null,
                "Conversación",
                a.subject.take(400),
                a.contact.company?.takeIf { it.isNotBlank() } ?: lookupName(a.contact),
                "Normal",
                a.start,
                a.end,
                a.description.take(2000),
                owner.ifBlank { null },
            )
        }
}

/**
 * Un solo Excel con llamadas y conversaciones de WhatsApp: todas las columnas de las dos
 * plantillas de Jorge, el tipo de actividad en cada fila y en blanco lo que no aplica.
 * "Fecha de vencimiento" es el momento en que terminó la llamada o la conversación.
 */
object DynamicsActivitiesSheet {
    const val CALL = "Llamada de teléfono"
    const val CONVERSATION = "Conversación"

    val headers = listOf(
        "(No modificar) Actividad",
        "(No modificar) Suma de comprobación de fila",
        "(No modificar) Última actualización",
        "Tipo de actividad",
        "Asunto",
        "Referente a",
        "Llamada a",
        "Número de teléfono",
        "Prioridad",
        "Fecha de inicio",
        "Comienzo real",
        "Fecha de vencimiento",
        "Duración",
        "Descripción",
        "Propietario",
        "Autor",
    )

    /** isConversation decide el tipo de cada fila. */
    fun rows(activities: List<PhoneCallActivity>, owner: String = "", isConversation: (PhoneCallActivity) -> Boolean): List<List<Any?>> =
        activities.sortedBy { it.start }.map { a ->
            val conv = isConversation(a)
            val who = owner.ifBlank { null }
            listOf(
                null, null, null,
                if (conv) CONVERSATION else CALL,
                a.subject.take(if (conv) 400 else 200),
                a.contact.company?.takeIf { it.isNotBlank() } ?: lookupName(a.contact),
                if (conv) null else a.contact.fullName,
                if (conv) null else a.phoneNumber,
                "Normal",
                a.start,
                if (conv) null else a.start,
                a.end,
                if (conv) null else a.durationMinutes,
                a.description.take(if (conv) 2000 else 3700),
                who,
                who,
            )
        }
}

/**
 * Nombre para las columnas de búsqueda de Dynamics ("Llamada a"): el nombre tal cual está en
 * el CRM; si hay varios contactos con ese nombre, la empresa (Cliente), que sí es única.
 */
fun lookupName(c: Contact): String {
    val name = c.crmName ?: c.fullName
    return if (c.crmNameUnique || c.company.isNullOrBlank()) name else c.company
}
