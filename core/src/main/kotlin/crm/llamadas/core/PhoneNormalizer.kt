package crm.llamadas.core

/**
 * Normaliza números de teléfono para poder compararlos aunque vengan escritos
 * de forma distinta ("+34 600 11 22 33", "0034600112233", "600-112-233").
 */
class PhoneNormalizer(private val countryCode: String = "34", private val nationalLength: Int = 9) {

    /** Devuelve solo los dígitos del número nacional, o null si no parece un teléfono. */
    fun normalize(raw: String?): String? {
        if (raw == null) return null
        var s = raw.trim()
        if (s.isEmpty()) return null
        // Excel a veces guarda los teléfonos como número: 600112233.0 o 6.00112233E8
        if (Regex("^[0-9.]+[eE][+]?[0-9]+$").matches(s) || Regex("^[0-9]+\\.0+$").matches(s)) {
            s = runCatching { java.math.BigDecimal(s).toBigInteger().toString() }.getOrDefault(s)
        }
        // Quita extensiones tipo "ext. 123" o "x123"
        s = s.replace(Regex("(?i)\\s*(ext\\.?|extensión|x)\\s*\\d+$"), "")
        val plus = s.startsWith("+")
        var digits = s.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        var international = plus
        if (!plus && digits.startsWith("00")) {
            digits = digits.drop(2)
            international = true
        } else if (!plus && digits.length == countryCode.length + nationalLength && digits.startsWith(countryCode)) {
            international = true // "34600112233" sin + también es habitual
        }
        if (international) {
            if (digits.startsWith(countryCode) && digits.length - countryCode.length == nationalLength) {
                return digits.drop(countryCode.length)
            }
            return "+$digits" // número extranjero: se conserva con su prefijo
        }
        return if (digits.length >= 3) digits else null
    }

    /** Clave secundaria con los últimos dígitos nacionales, para coincidencias más tolerantes. */
    fun tailKey(normalized: String): String? {
        val d = normalized.filter { it.isDigit() }
        return if (d.length >= nationalLength) d.takeLast(nationalLength) else null
    }
}
