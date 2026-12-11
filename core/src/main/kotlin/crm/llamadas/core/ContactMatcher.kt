package crm.llamadas.core

class ContactMatcher(contacts: List<Contact>, private val normalizer: PhoneNormalizer = PhoneNormalizer()) {
    private val exact = HashMap<String, Contact>()
    private val tail = HashMap<String, Contact>()

    init {
        for (c in contacts) for (p in c.phones) {
            val n = normalizer.normalize(p) ?: continue
            exact.putIfAbsent(n, c)
            normalizer.tailKey(n)?.let { tail.putIfAbsent(it, c) }
        }
    }

    val phoneCount: Int get() = exact.size

    fun find(number: String?): Contact? {
        val n = normalizer.normalize(number) ?: return null
        exact[n]?.let { return it }
        val t = normalizer.tailKey(n) ?: return null
        return tail[t]
    }
}
