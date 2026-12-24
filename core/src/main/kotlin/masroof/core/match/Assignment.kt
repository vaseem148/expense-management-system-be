package masroof.core.match

/**
 * The cheapest way to give every row a column of its own (the Hungarian algorithm with potentials, rows inserted one after the other).
 * Taking the best partner for each payment in turn would be wrong: the first one takes what the second one needed.
 *
 * There are at least as many columns as rows. `FORBIDDEN` marks a pair that must not be; a row always needs some column that is allowed.
 */
internal class Assignment(
    private val cost: Array<LongArray>,
) {
    private val rows = cost.size
    private val columns = cost.firstOrNull()?.size ?: 0

    /** Rows that nobody asked for take the columns that are left over, for nothing. So every column has a row. */
    private val nobody = LongArray(columns)

    // Row 0 and column 0 are helpers, so real ones are counted from 1. rowOf[c] is the row that has column c.
    private val rowPotential = LongArray(columns + 1)
    private val columnPotential = LongArray(columns + 1)
    private val rowOf = IntArray(columns + 1)

    init {
        require(cost.all { it.size == columns } && columns >= rows) { "every row needs a column of its own" }
        for (row in 1..columns) insert(row)
    }

    /** The column of every row. */
    fun columnOfRow(): IntArray {
        val result = IntArray(rows)
        for (column in 1..columns) if (rowOf[column] <= rows) result[rowOf[column] - 1] = column - 1
        return result
    }

    fun total(): Long = columnOfRow().withIndex().sumOf { (row, column) -> cost[row][column] }

    /**
     * How much dearer the whole becomes when this row must not have the column that it has now. Zero: another solution is just as good.
     *
     * Nothing is solved again. The row takes another column, the row that had it takes the next one, and so on until somebody takes the column
     * that was given up. The cheapest such round is a shortest path over the reduced costs, which are never below zero (Dijkstra). It only
     * works because no column is ever free: that is what the empty rows are for.
     */
    fun regret(row: Int): Long {
        val given = (1..columns).first { rowOf[it] == row + 1 }
        val distance = LongArray(columns + 1) { Long.MAX_VALUE }
        val done = BooleanArray(columns + 1)
        var current = row + 1
        var walked = 0L
        while (true) {
            var nearest = 0
            for (column in 1..columns) {
                if (done[column]) continue
                if (current != row + 1 || column != given) {
                    val length = walked + reduced(current, column)
                    if (length < distance[column]) distance[column] = length
                }
                if (nearest == 0 || distance[column] < distance[nearest]) nearest = column
            }
            if (nearest == given) return distance[given]
            done[nearest] = true
            walked = distance[nearest]
            current = rowOf[nearest]
        }
    }

    /** Finds the cheapest chain of changes that ends at a free column, and makes them. */
    private fun insert(row: Int) {
        rowOf[0] = row
        val cheapest = LongArray(columns + 1) { Long.MAX_VALUE }
        val cameFrom = IntArray(columns + 1)
        val seen = BooleanArray(columns + 1)
        var column = 0
        do {
            seen[column] = true
            val current = rowOf[column]
            var step = Long.MAX_VALUE
            var next = 0
            for (candidate in 1..columns) {
                if (seen[candidate]) continue
                val length = reduced(current, candidate)
                if (length < cheapest[candidate]) {
                    cheapest[candidate] = length
                    cameFrom[candidate] = column
                }
                if (cheapest[candidate] < step) {
                    step = cheapest[candidate]
                    next = candidate
                }
            }
            for (any in 0..columns) {
                if (seen[any]) {
                    rowPotential[rowOf[any]] += step
                    columnPotential[any] -= step
                } else {
                    cheapest[any] -= step
                }
            }
            column = next
        } while (rowOf[column] != 0)
        while (column != 0) {
            rowOf[column] = rowOf[cameFrom[column]]
            column = cameFrom[column]
        }
    }

    /** What this pair costs beyond the potentials: never below zero, and zero for the pairs that were chosen. */
    private fun reduced(
        row: Int,
        column: Int,
    ): Long = (if (row <= rows) cost[row - 1] else nobody)[column - 1] - rowPotential[row] - columnPotential[column]

    companion object {
        /** Dearer than any solution without it, and small enough to be added up. */
        const val FORBIDDEN = 1_000_000_000_000L
    }
}
