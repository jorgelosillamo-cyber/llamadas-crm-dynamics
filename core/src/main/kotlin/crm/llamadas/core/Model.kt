package crm.llamadas.core

import java.time.LocalDateTime

data class Contact(
    val fullName: String,
    val phones: List<String>,
    val email: String? = null,
    val company: String? = null,
    /** GUID de Dynamics de la columna oculta "(No modificar) Contacto", si viene en el Excel. */
    val crmId: String? = null,
)

enum class CallType { INCOMING, OUTGOING, MISSED, REJECTED, OTHER }

data class CallRecord(
    val number: String,
    val type: CallType,
    val start: LocalDateTime,
    val durationSeconds: Long,
    val source: String = "Teléfono",
)

/** Una fila del Excel de actividades. */
data class PhoneCallActivity(
    val subject: String,
    val phoneNumber: String,
    val outgoing: Boolean,
    val regarding: String,
    val durationMinutes: Long,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val description: String,
    val contact: Contact,
)
