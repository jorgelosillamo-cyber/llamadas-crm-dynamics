package crm.llamadas.core

import java.time.LocalDateTime

data class Contact(
    val fullName: String,
    val phones: List<String>,
    val email: String? = null,
    val company: String? = null,
    /** GUID de Dynamics de la columna oculta "(No modificar) Contacto", si viene en el Excel. */
    val crmId: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val jobTitle: String? = null,
    /** Nombre de la columna de cada teléfono ("Teléfono móvil", "Teléfono del trabajo"…), en el mismo orden que phones. */
    val phoneLabels: List<String> = emptyList(),
    /** true si es un Cliente (empresa) y no un Contacto (persona). */
    val isCompany: Boolean = false,
    /** Nombre exactamente como está en Dynamics (con "..", etc.): es el que busca la importación. */
    val crmName: String? = null,
    /** false si otro registro del Excel tiene el mismo nombre (Dynamics no sabría a cuál asignarlo). */
    val crmNameUnique: Boolean = true,
)

enum class CallType { INCOMING, OUTGOING, MISSED, REJECTED, OTHER }

data class CallRecord(
    val number: String,
    val type: CallType,
    val start: LocalDateTime,
    val durationSeconds: Long,
    val source: String = "Teléfono",
    /** Resumen dictado al terminar la llamada. */
    val note: String? = null,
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
