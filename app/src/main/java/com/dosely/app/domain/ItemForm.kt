package com.dosely.app.domain

/**
 * Raw Add / Edit item form data, exactly as entered. [ItemFormValidator] turns it into a [ValidItem]
 * at save time (DESIGN.md section 3.1).
 *
 * @property dailyTimes draft time rows in entry order, as minutes after local midnight.
 * @property remainingCountEdited true when the user changed the count field in this draft; a committed
 *   count edit advances the manual count revision (DESIGN.md section 7). On Edit an unedited count never
 *   overwrites the stored count, so a draft opened before a newer stock change cannot roll it back.
 * @property lowStockThresholdEdited true when the user changed the threshold field in this draft. On Edit an
 *   unedited threshold never overwrites the stored threshold.
 */
data class ItemForm(
    val name: String = "",
    val category: ItemCategory? = null,
    val notes: String = "",
    val dailyTimes: List<Int> = emptyList(),
    val remindersEnabled: Boolean = true,
    val supplyTrackingEnabled: Boolean = false,
    val remainingCount: String = "",
    val lowStockThreshold: String = "",
    val remainingCountEdited: Boolean = false,
    val lowStockThresholdEdited: Boolean = false,
)

/** Validated form data, ready to be written. */
data class ValidItem(
    val name: String,
    val category: ItemCategory,
    val notes: String?,
    val dailyTimes: List<Int>,
    val remindersEnabled: Boolean,
    val supplyTrackingEnabled: Boolean,
    val remainingCount: Int?,
    val lowStockThreshold: Int?,
    val remainingCountEdited: Boolean,
    val lowStockThresholdEdited: Boolean = false,
)

enum class ItemFormError {
    NAME_BLANK,
    CATEGORY_MISSING,
    TIME_DUPLICATE,
    TIME_OUT_OF_RANGE,
    NUMBER_MISSING,
    NUMBER_NOT_WHOLE,
    NUMBER_NEGATIVE,
    NUMBER_TOO_LARGE,
}

/**
 * Field errors for one save attempt.
 *
 * @property timeRows errors keyed by the index of the offending draft time row.
 */
data class ItemFormErrors(
    val name: ItemFormError? = null,
    val category: ItemFormError? = null,
    val timeRows: Map<Int, ItemFormError> = emptyMap(),
    val remainingCount: ItemFormError? = null,
    val lowStockThreshold: ItemFormError? = null,
) {
    val isEmpty: Boolean
        get() = name == null && category == null && timeRows.isEmpty() &&
            remainingCount == null && lowStockThreshold == null

    val hasBasicErrors: Boolean get() = name != null || category != null
    val hasScheduleErrors: Boolean get() = timeRows.isNotEmpty()
    val hasSupplyErrors: Boolean get() = remainingCount != null || lowStockThreshold != null
}

sealed interface ItemValidation {
    data class Valid(val item: ValidItem) : ItemValidation
    data class Invalid(val errors: ItemFormErrors) : ItemValidation
}

sealed interface WholeNumberParse {
    data class Value(val value: Int) : WholeNumberParse
    data class Error(val error: ItemFormError) : WholeNumberParse
}

object ItemFormValidator {

    const val MINUTES_PER_DAY = 24 * 60

    /** Largest stored count or threshold: the Room column is a 32-bit Int. */
    const val MAX_WHOLE_NUMBER = Int.MAX_VALUE

    private val signedDigits = Regex("""^([+-]?)(\d+)$""")

    fun validate(form: ItemForm): ItemValidation {
        val name = form.name.trim()
        val nameError = if (name.isEmpty()) ItemFormError.NAME_BLANK else null
        val categoryError = if (form.category == null) ItemFormError.CATEGORY_MISSING else null

        val timeErrors = mutableMapOf<Int, ItemFormError>()
        val seen = mutableSetOf<Int>()
        form.dailyTimes.forEachIndexed { index, minute ->
            when {
                minute !in 0 until MINUTES_PER_DAY -> timeErrors[index] = ItemFormError.TIME_OUT_OF_RANGE
                !seen.add(minute) -> timeErrors[index] = ItemFormError.TIME_DUPLICATE
            }
        }

        // Count and threshold are validated only while tracking is on; otherwise the saved values are kept.
        var count: Int? = null
        var threshold: Int? = null
        var countError: ItemFormError? = null
        var thresholdError: ItemFormError? = null
        if (form.supplyTrackingEnabled) {
            when (val parsed = parseWholeNumber(form.remainingCount)) {
                is WholeNumberParse.Value -> count = parsed.value
                is WholeNumberParse.Error -> countError = parsed.error
            }
            when (val parsed = parseWholeNumber(form.lowStockThreshold)) {
                is WholeNumberParse.Value -> threshold = parsed.value
                is WholeNumberParse.Error -> thresholdError = parsed.error
            }
        }

        val errors = ItemFormErrors(
            name = nameError,
            category = categoryError,
            timeRows = timeErrors,
            remainingCount = countError,
            lowStockThreshold = thresholdError,
        )
        if (!errors.isEmpty) return ItemValidation.Invalid(errors)

        return ItemValidation.Valid(
            ValidItem(
                name = name,
                category = form.category!!,
                notes = form.notes.takeUnless { it.isBlank() },
                dailyTimes = form.dailyTimes.sorted(),
                remindersEnabled = form.remindersEnabled,
                supplyTrackingEnabled = form.supplyTrackingEnabled,
                remainingCount = count,
                lowStockThreshold = threshold,
                remainingCountEdited = form.remainingCountEdited,
                lowStockThresholdEdited = form.lowStockThresholdEdited,
            ),
        )
    }

    /** Accepts zero and nonnegative whole numbers up to [MAX_WHOLE_NUMBER]; surrounding spaces are ignored. */
    fun parseWholeNumber(text: String): WholeNumberParse {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return WholeNumberParse.Error(ItemFormError.NUMBER_MISSING)
        val match = signedDigits.matchEntire(trimmed)
            ?: return WholeNumberParse.Error(ItemFormError.NUMBER_NOT_WHOLE)
        val (sign, digits) = match.destructured
        val magnitude = digits.trimStart('0')
        if (magnitude.isEmpty()) return WholeNumberParse.Value(0)
        if (sign == "-") return WholeNumberParse.Error(ItemFormError.NUMBER_NEGATIVE)
        val value = magnitude.toBigInteger()
        if (value > MAX_WHOLE_NUMBER.toBigInteger()) return WholeNumberParse.Error(ItemFormError.NUMBER_TOO_LARGE)
        return WholeNumberParse.Value(value.toInt())
    }
}
