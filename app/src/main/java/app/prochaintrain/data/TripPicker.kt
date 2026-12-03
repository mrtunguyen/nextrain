package app.prochaintrain.data

/** Chooses which saved trip a widget shows. */
object TripPicker {
    /** The pinned trip if there is one, otherwise the trip the traveller is most likely to make next. */
    fun pick(trips: List<Trip>, pinnedId: String?, now: Long): Trip? =
        trips.firstOrNull { it.id == pinnedId } ?: auto(trips, now)

    /** The trip whose usual travel time is now, or comes up soonest. */
    fun auto(trips: List<Trip>, now: Long): Trip? =
        trips.minByOrNull { it.alerts.minutesUntilOpen(now) ?: Int.MAX_VALUE }

    /**
     * Pin to use after the traveller taps to see another trip: the next one in the list,
     * or null (automatic) when that brings them back to the automatic choice.
     */
    fun cycle(trips: List<Trip>, pinnedId: String?, now: Long): String? {
        if (trips.size < 2) return null
        val shown = pick(trips, pinnedId, now) ?: return null
        val next = trips[(trips.indexOf(shown) + 1) % trips.size]
        return if (next.id == auto(trips, now)?.id) null else next.id
    }
}
