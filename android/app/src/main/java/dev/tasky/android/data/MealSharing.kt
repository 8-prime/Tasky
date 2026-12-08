package dev.tasky.android.data

import dev.tasky.api.MealShareResponse
import dev.tasky.api.RedeemMealShareResponse

/**
 * Sharing meals with other households on the same server, as copies (docs/API.md, "Sharing
 * meals"), or as a PDF. Online only: the calls go straight to the server.
 */
interface MealSharing {
    /** A share code for [mealId]. */
    suspend fun share(mealId: String): MealShareResponse

    /** Copies the shared meal into this household and syncs, so the copy is here to open. */
    suspend fun redeem(code: String): RedeemMealShareResponse

    /** The recipe typeset as a cookbook page (PDF bytes), scaled to [servings]. */
    suspend fun pdf(mealId: String, servings: Int): ByteArray
}
