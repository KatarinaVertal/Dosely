package com.dosely.app.domain

/** Stock qualification from DESIGN.md section 4.3. Pure, so Today and (in step 6) Refills share one definition. */
object StockRules {

    /** Out of stock: supply tracking is enabled, a schedule exists, and the remaining count is zero. */
    fun isOutOfStock(trackingEnabled: Boolean, hasSchedule: Boolean, remainingCount: Int?): Boolean =
        trackingEnabled && hasSchedule && remainingCount == 0
}
