package masroof.service.reading

import masroof.core.claim.ClaimState
import masroof.core.expense.MerchantName
import masroof.core.receipt.CategoryWords
import masroof.service.api.CategorySuggestion
import masroof.service.api.SuggestionSource
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CategoryTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** Suggests a category: what this person chose for this shop before, then what others chose, then what the words on the receipt say. */
internal fun JdbcTransaction.suggestCategory(
    ownerId: Uuid,
    worldId: Uuid,
    merchant: String?,
    lines: List<String>,
): CategorySuggestion? {
    val key = merchant?.let(MerchantName::key).orEmpty()
    if (key.isNotEmpty()) {
        usual((ExpenseTable.merchantKey eq key) and (ExpenseTable.ownerId eq ownerId))?.let { (category, share) ->
            return CategorySuggestion(category, SuggestionSource.my_history, share)
        }
        // Of others only what they have handed in: a draft is nobody's business.
        val handedIn = (ClaimTable.state neq ClaimState.draft) and (ExpenseTable.worldId inList listOf(COMPANY_WORLD, worldId))
        usual((ExpenseTable.merchantKey eq key) and handedIn)?.let { (category, share) ->
            return CategorySuggestion(category, SuggestionSource.company_history, share - 8)
        }
    }
    val guess = CategoryWords.guess(merchant, lines) ?: return null
    val category =
        CategoryTable
            .select(CategoryTable.id)
            .where { CategoryTable.code eq guess.category.name }
            .singleOrNull()
            ?.get(CategoryTable.id) ?: return null
    return CategorySuggestion(
        category,
        if (guess.byName) SuggestionSource.merchant_words else SuggestionSource.receipt_words,
        guess.confidence,
    )
}

/** The category that was chosen most often lately, with a confidence that grows with the number and the agreement. */
private fun usual(condition: Op<Boolean>): Pair<Uuid, Int>? {
    val lately =
        ExpenseTable
            .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
            .select(ExpenseTable.categoryId)
            .where { condition and ExpenseTable.categoryId.isNotNull() }
            .orderBy(ExpenseTable.spentOn, SortOrder.DESC)
            .limit(LATELY)
            .mapNotNull { it[ExpenseTable.categoryId] }
    val (category, times) = lately.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return null
    val agreement = times.toDouble() / lately.size
    return category to (55 + 30 * agreement + 4 * minOf(times, 3)).toInt()
}

private const val LATELY = 10
