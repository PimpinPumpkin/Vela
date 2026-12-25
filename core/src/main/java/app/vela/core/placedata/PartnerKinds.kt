package app.vela.core.placedata

/**
 * The buttons a partner link can stand for. 1 and 4 are Google's own action types (Reserve a table, Order online); 101 and 102
 * are Vela's for the two Apple Maps buttons Google's list has no type for here, numbered clear of Google's so a Google type can
 * never collide. [label] and [shortLabel] are the words the pills show, the same as Google's for 1 and 4.
 */
object PartnerKinds {
    const val RESERVE = 1
    const val ORDER = 4
    const val BOOK_ROOM = 101
    const val TICKETS = 102

    /** The kinds Apple's links are read for, in the order the pills show (Google lists Reserve first, then Order). */
    val ALL = listOf(RESERVE, ORDER, BOOK_ROOM, TICKETS)

    fun label(kind: Int): String? = when (kind) {
        RESERVE -> "Reserve a table"
        ORDER -> "Order online"
        BOOK_ROOM -> "Book a room"
        TICKETS -> "Tickets"
        else -> null
    }

    fun shortLabel(kind: Int): String? = when (kind) {
        RESERVE -> "Reserve"
        ORDER -> "Order"
        BOOK_ROOM -> "Book"
        TICKETS -> "Tickets"
        else -> null
    }
}
