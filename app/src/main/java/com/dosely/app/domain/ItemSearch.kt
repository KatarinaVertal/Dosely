package com.dosely.app.domain

/** My Items category filters, in display order (WIREFRAMES.md). [ALL] matches every category. */
enum class CategoryFilter(val label: String, val category: ItemCategory?) {
    ALL("All", null),
    MEDICATION("Medication", ItemCategory.MEDICATION),
    SUPPLEMENT("Supplement", ItemCategory.SUPPLEMENT),
    OTHER("Other", ItemCategory.OTHER),
    ;

    fun matches(category: ItemCategory): Boolean = this.category == null || this.category == category
}

object ItemSearch {

    /** Case-insensitive substring match on the name. A blank query matches every name. */
    fun nameMatches(name: String, query: String): Boolean {
        val needle = query.trim()
        return needle.isEmpty() || name.contains(needle, ignoreCase = true)
    }

    /** Combines the name query with the category predicate (DESIGN.md section 3.1). */
    fun filter(items: List<Item>, query: String, filter: CategoryFilter): List<Item> =
        items.filter { filter.matches(it.category) && nameMatches(it.name, query) }

    /** Cabinet order: name (case-insensitive), then the stable item ID so equal names keep a fixed order. */
    val cabinetOrder: Comparator<Item> =
        compareBy<Item, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.id }
}
