package dev.tasky.android.data

import dev.tasky.api.MealShareResponse
import dev.tasky.api.RedeemMealShareResponse

/**
 * Sharing meals with other households on the same server, as copies (docs/API.md, "Sharing
 * meals"). Online only: both calls go straight to the server.
 */
interface MealSharing {
    /** A share code for [mealId]. */
    suspend fun share(mealId: String): MealShareResponse

    /** Copies the shared meal into this household and syncs, so the copy is here to open. */
    suspend fun redeem(code: String): RedeemMealShareResponse
}
