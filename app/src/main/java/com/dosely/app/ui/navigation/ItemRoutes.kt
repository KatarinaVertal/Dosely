package com.dosely.app.ui.navigation

/** Form section that receives focus when the form opens (DESIGN.md section 3.1). */
enum class FormSection { BASIC, SCHEDULE, SUPPLY }

/** Child destinations of the item flow. They are not bottom-navigation tabs. */
object ItemRoutes {
    const val ARG_ITEM_ID = "itemId"
    const val ARG_SECTION = "section"

    const val DETAILS = "item_details/{$ARG_ITEM_ID}"
    const val ADD = "add_item"
    const val EDIT = "edit_item/{$ARG_ITEM_ID}?$ARG_SECTION={$ARG_SECTION}"

    fun details(itemId: Long): String = "item_details/$itemId"
    fun edit(itemId: Long, section: FormSection): String = "edit_item/$itemId?$ARG_SECTION=${section.name}"
}
