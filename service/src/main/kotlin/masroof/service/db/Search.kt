package masroof.service.db

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.append
import org.jetbrains.exposed.v1.core.or

/**
 * The search field of the lists: every word has to stand in one of the columns, in any order and case. "priya hotel" finds the hotels of
 * Priya, whichever column says so.
 */
fun containsWords(
    typed: String?,
    vararg columns: Column<out String?>,
): Op<Boolean> {
    val words =
        typed
            .orEmpty()
            .replace("\u0000", "")
            .split(Regex("\\s+"))
            .filter(String::isNotEmpty)
            .take(MOST_WORDS)
    return words
        .map { word -> columns.map { contains(it, word) }.reduce(Op<Boolean>::or) }
        .fold(Op.TRUE as Op<Boolean>, Op<Boolean>::and)
}

private fun contains(
    column: Column<out String?>,
    word: String,
): Op<Boolean> =
    object : Op<Boolean>() {
        // % and _ are ordinary signs here: whoever looks for "50%" does not mean everything with a 50 in it.
        private val pattern = "%" + word.replace(Regex("""[\\%_]""")) { "\\" + it.value } + "%"

        override fun toQueryBuilder(queryBuilder: QueryBuilder) =
            queryBuilder {
                append("(", column, " ilike ")
                registerArgument(TextColumnType(), pattern)
                append(")")
            }
    }

private const val MOST_WORDS = 8
