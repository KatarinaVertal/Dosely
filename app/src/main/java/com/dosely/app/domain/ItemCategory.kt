package com.dosely.app.domain

/** The three fixed categories. Stored by [name] in Room (DESIGN.md section 4.2); labels come from the app. */
enum class ItemCategory(val label: String) {
    MEDICATION("Medication"),
    SUPPLEMENT("Supplement"),
    OTHER("Other"),
}
