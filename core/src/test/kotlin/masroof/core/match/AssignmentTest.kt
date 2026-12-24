package masroof.core.match

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll

class AssignmentTest :
    StringSpec({
        /** Tries every way to give each row a column of its own. */
        fun cheapest(
            cost: Array<LongArray>,
            row: Int = 0,
            taken: Set<Int> = emptySet(),
        ): Long =
            if (row == cost.size) {
                0
            } else {
                cost[row].indices.filter { it !in taken }.minOf { cost[row][it] + cheapest(cost, row + 1, taken + it) }
            }

        val tables =
            arbitrary { source ->
                val random = source.random
                val rows = random.nextInt(1, 7)
                val columns = random.nextInt(rows, 8)
                // small numbers, so that ties are common; some pairs are forbidden
                Array(rows) {
                    LongArray(columns) {
                        val forbidden = random.nextInt(6) == 0
                        if (forbidden) Assignment.FORBIDDEN else random.nextLong(0, 12)
                    }
                }
            }

        "it is as cheap as the best of all possibilities, up to 6 x 7" {
            checkAll(2_000, tables) { cost ->
                val assignment = Assignment(cost)
                assignment.total() shouldBe cheapest(cost)
                assignment.columnOfRow().toSet().size shouldBe cost.size
            }
        }

        "the regret is what the best solution without this pair costs more" {
            checkAll(1_000, tables) { cost ->
                if (cost[0].size > 1) {
                    val assignment = Assignment(cost)
                    val columns = assignment.columnOfRow()
                    for (row in cost.indices) {
                        val without = Array(cost.size) { cost[it].copyOf() }
                        // dearer than any number of forbidden pairs: it must not be taken, also when nothing else is allowed
                        without[row][columns[row]] = 100 * Assignment.FORBIDDEN
                        assignment.regret(row) shouldBe cheapest(without) - cheapest(cost)
                    }
                    // looking at it has changed nothing
                    assignment.columnOfRow() shouldBe columns
                }
            }
        }

        "the first payment does not take what the second one needs" {
            Assignment(arrayOf(longArrayOf(1, 2), longArrayOf(1, 100))).columnOfRow() shouldBe intArrayOf(1, 0)
        }

        "two hundred payments and receipts take no time" {
            val random = kotlin.random.Random(7)
            val cost = Array(200) { LongArray(400) { random.nextLong(0, 100) } }
            val began = System.nanoTime()
            val assignment = Assignment(cost)
            repeat(200) { assignment.regret(it) }
            (System.nanoTime() - began < 10_000_000_000L) shouldBe true
        }
    })
