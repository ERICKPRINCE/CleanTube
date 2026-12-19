package com.example.cleantube

/** Which rows are ticked in edit mode. Plain Kotlin, so it is unit-tested without Android. */
class EditSelection {
    private val ids = LinkedHashSet<String>()

    val size: Int get() = ids.size

    fun contains(id: String): Boolean = id in ids

    /** Ticks the id if it was not ticked and unticks it if it was. Returns whether it is ticked now. */
    fun toggle(id: String): Boolean = if (ids.remove(id)) false else ids.add(id)

    fun clear() {
        ids.clear()
    }

    fun selectAll(all: Collection<String>) {
        ids.addAll(all)
    }

    fun allSelected(all: Collection<String>): Boolean = all.isNotEmpty() && all.all { it in ids }

    /** Forgets ids that are no longer in the list, for example after a download finished or was removed. */
    fun retainOnly(valid: Collection<String>) {
        ids.retainAll(valid.toSet())
    }

    fun snapshot(): List<String> = ids.toList()
}
