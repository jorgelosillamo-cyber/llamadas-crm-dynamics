package crm.llamadas.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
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
            description = "$desc. Duración: ${formatDuration(call.durationSeconds)}. Registrada desde el móvil.",
            contact = contact,
        )
    }

    private fun formatDuration(s: Long): String = "%d:%02d".format(s / 60, s % 60)
}

/**
 * Columnas del Excel de salida. Los nombres coinciden con los nombres para mostrar
 * de la entidad "Llamada de teléfono" de Dynamics 365 en español, para que el
 * asistente de importación las asigne solo.
 */
object DynamicsPhoneCallSheet {
    val headers = listOf(
        "Asunto",
        "Número de teléfono",
        "Dirección",
        "Referente a",
        "Duración",
        "Inicio real",
        "Fin real",
        "Fecha de vencimiento",
        "Estado de la actividad",
        "Descripción",
    )

    fun rows(activities: List<PhoneCallActivity>, dateFormat: String = "dd/MM/yyyy HH:mm"): List<List<Any?>> {
        val f = DateTimeFormatter.ofPattern(dateFormat)
        return activities.map { a ->
            listOf(
                a.subject,
                a.phoneNumber,
                if (a.outgoing) "Saliente" else "Entrante",
                a.regarding,
                a.durationMinutes,
                a.start.format(f),
                a.end.format(f),
                a.start.format(f),
                "Completada",
                a.description,
            )
        }
    }
}
