package masroof.service.db

import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.upsertReturning

/**
 * Numbers without gaps: C-2026-00001, C-2026-00002 ... The counter is a row that stays locked until the transaction ends. So two people who
 * hand in at the same moment get two numbers in a row, and one that fails gives its number back. Because everybody waits for it, it is
 * always the last lock that a transaction takes.
 */
fun JdbcTransaction.nextNumber(
    kind: NumberKind,
    year: Int,
): String = nextNumbers(kind, year, 1).single()

/** So many numbers in a row, for whoever writes many claims at once. */
@Suppress("UnusedReceiverParameter")
fun JdbcTransaction.nextNumbers(
    kind: NumberKind,
    year: Int,
    count: Int,
): List<String> {
    require(count > 0) { "no numbers wanted" }
    val last =
        NumberCounterTable
            .upsertReturning(
                NumberCounterTable.kind,
                NumberCounterTable.year,
                returning = listOf(NumberCounterTable.last),
                onUpdate = { it[NumberCounterTable.last] = NumberCounterTable.last + count },
            ) {
                it[NumberCounterTable.kind] = kind
                it[NumberCounterTable.year] = year
                it[NumberCounterTable.last] = count
            }.single()[NumberCounterTable.last]
    return (last - count + 1..last).map { number ->
        when (kind) {
            NumberKind.claim -> "C-$year-${number.toString().padStart(5, '0')}"
            NumberKind.payment -> "P-$year-${number.toString().padStart(4, '0')}"
        }
    }
}
