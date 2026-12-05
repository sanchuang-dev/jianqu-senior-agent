package cn.sanchuang.jianqu.admission

import java.util.UUID

/** A single durable record: never discard a pending write before its outcome is known.
 * The caller scopes the storage to the environment, origin and device UUID. */
internal class RentalOrderJournal(
    private val read: () -> String?,
    private val write: (String?) -> Boolean
) {
    sealed interface Entry
    data class Pending(val planId: String, val key: String) : Entry
    data class Active(val orderId: String) : Entry

    private fun uuid(value: String): String {
        require(UUID.fromString(value).toString() == value.lowercase()) { "Invalid order journal UUID" }
        return value
    }

    fun current(): Entry? {
        val raw = read() ?: return null
        val parts = raw.split('|')
        return when {
            parts.size == 3 && parts[0] == "pending" -> Pending(uuid(parts[1]), uuid(parts[2]))
            parts.size == 2 && parts[0] == "active" -> Active(uuid(parts[1]))
            else -> throw IllegalArgumentException("Invalid rental order journal")
        }
    }

    fun begin(entry: Pending): Boolean =
        current() == null && write("pending|" + uuid(entry.planId) + "|" + uuid(entry.key))

    fun accept(orderId: String, terminal: Boolean): Boolean {
        val prior = current()
        if (prior is Active && prior.orderId != orderId) return false
        if (prior == null) return false
        return write(if (terminal) null else "active|" + uuid(orderId))
    }
}
