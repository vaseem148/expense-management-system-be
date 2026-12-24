package masroof.service.reading

import masroof.service.files.Grey
import kotlin.math.max
import kotlin.math.min

/** Where the paper lies in a photo, and how bright it is at each place. */
internal class PaperSheet private constructor(
    /** Pixels along one side of a cell of [light]. */
    val cell: Int,
    /** The brightness of the empty paper, for cells of [cell] pixels. */
    val light: Array<DoubleArray>,
    private val lefts: IntArray,
    private val rights: IntArray,
    val top: Int,
    val bottom: Int,
) {
    val left: Int = (top until bottom).minOf { lefts[it] }
    val right: Int = (top until bottom).maxOf { rights[it] }

    /** Some points around the paper, enough to know how much room it needs when it is turned. */
    val outline: List<Pair<Double, Double>> =
        (top until bottom step max(1, (bottom - top) / 40)).flatMap {
            listOf(lefts[it].toDouble() to it.toDouble(), rights[it].toDouble() to it.toDouble())
        } + listOf(lefts[bottom - 1].toDouble() to bottom.toDouble(), rights[bottom - 1].toDouble() to bottom.toDouble())

    fun leftAt(y: Int): Int = lefts[y]

    fun rightAt(y: Int): Int = rights[y]

    companion object {
        /** The brightness of the paper changes slowly, also in a shadow. Where it jumps, the paper ends. */
        private const val JUMP = 0.17

        /** Less than this share of the picture is no paper that somebody photographed: then the whole picture counts. */
        private const val SMALLEST = 0.12

        fun findIn(photo: Grey): PaperSheet {
            val cell = max(6, photo.width / 90)
            val columns = max(1, photo.width / cell)
            val rows = max(1, photo.height / cell)
            val light = lightest(photo, cell, columns, rows)
            val paper = grow(light, columns, rows)
            val whole = paper.sumOf { row -> row.count { it } } < columns * rows * SMALLEST
            if (whole) paper.forEach { it.fill(true) }
            spread(light, paper)
            val smooth = smoothed(smoothed(light))
            return sheetOf(photo, cell, smooth, paper, columns, rows)
        }

        /** For each cell a brightness that nine of ten of its pixels do not reach: that is the paper, also between letters. */
        private fun lightest(
            photo: Grey,
            cell: Int,
            columns: Int,
            rows: Int,
        ): Array<DoubleArray> =
            Array(rows) { row ->
                DoubleArray(columns) { column ->
                    val counts = IntArray(256)
                    for (y in row * cell until min(photo.height, (row + 1) * cell)) {
                        for (x in column * cell until min(photo.width, (column + 1) * cell)) counts[photo[x, y]]++
                    }
                    var left = max(1, counts.sum() / 8)
                    var value = 255
                    while (value > 0 && left - counts[value] > 0) left -= counts[value--]
                    value.toDouble()
                }
            }

        /** From the brightest place in the middle outwards, as long as the brightness does not jump. */
        private fun grow(
            light: Array<DoubleArray>,
            columns: Int,
            rows: Int,
        ): Array<BooleanArray> {
            val paper = Array(rows) { BooleanArray(columns) }
            val middle =
                (rows / 4..rows * 3 / 4).flatMap { row -> (columns / 4..columns * 3 / 4).map { row to it } }.filter {
                    it.first < rows && it.second < columns
                }
            val start = middle.maxByOrNull { (row, column) -> light[row][column] } ?: return paper
            val todo = ArrayDeque(listOf(start))
            paper[start.first][start.second] = true
            while (todo.isNotEmpty()) {
                val (row, column) = todo.removeFirst()
                for ((nextRow, nextColumn) in listOf(
                    row - 1 to column,
                    row + 1 to column,
                    row to column - 1,
                    row to column + 1,
                )) {
                    if (nextRow !in 0 until rows || nextColumn !in 0 until columns || paper[nextRow][nextColumn]) continue
                    val here = light[row][column]
                    val there = light[nextRow][nextColumn]
                    if (there < here * (1 - JUMP) || there > here * (1 + JUMP)) continue
                    paper[nextRow][nextColumn] = true
                    todo += nextRow to nextColumn
                }
            }
            return paper
        }

        /** Cells outside of the paper take the brightness of the nearest paper, so that the edge does not get a halo. */
        private fun spread(
            light: Array<DoubleArray>,
            paper: Array<BooleanArray>,
        ) {
            val known = Array(paper.size) { paper[it].copyOf() }
            var border = known.indices.flatMap { row -> known[row].indices.filter { known[row][it] }.map { row to it } }
            while (border.isNotEmpty()) {
                val next = mutableListOf<Pair<Int, Int>>()
                for ((row, column) in border) {
                    for ((nextRow, nextColumn) in listOf(
                        row - 1 to column,
                        row + 1 to column,
                        row to column - 1,
                        row to column + 1,
                    )) {
                        if (nextRow !in known.indices || nextColumn !in known[0].indices || known[nextRow][nextColumn]) continue
                        light[nextRow][nextColumn] = light[row][column]
                        known[nextRow][nextColumn] = true
                        next += nextRow to nextColumn
                    }
                }
                border = next
            }
        }

        private fun smoothed(light: Array<DoubleArray>): Array<DoubleArray> =
            Array(light.size) { row ->
                DoubleArray(light[0].size) { column ->
                    var sum = 0.0
                    var count = 0
                    for (y in max(0, row - 1)..min(light.size - 1, row + 1)) {
                        for (x in max(0, column - 1)..min(light[0].size - 1, column + 1)) {
                            sum += light[y][x]
                            count++
                        }
                    }
                    sum / count
                }
            }

        /** The paper has straight edges and no holes: the convex hull of its cells, as a left and a right end for each row of pixels. */
        private fun sheetOf(
            photo: Grey,
            cell: Int,
            light: Array<DoubleArray>,
            paper: Array<BooleanArray>,
            columns: Int,
            rows: Int,
        ): PaperSheet {
            val points = mutableListOf<Pair<Int, Int>>()
            for (row in 0 until rows) {
                val first = paper[row].indexOf(true)
                if (first < 0) continue
                val last = paper[row].lastIndexOf(true)
                val left = if (first == 0) 0 else first * cell
                val right = if (last == columns - 1) photo.width else (last + 1) * cell
                val top = row * cell
                val bottom = if (row == rows - 1) photo.height else (row + 1) * cell
                points += listOf(left to top, right to top, left to bottom, right to bottom)
            }
            val hull = hull(points)
            val lefts = IntArray(photo.height) { photo.width }
            val rights = IntArray(photo.height)
            for (index in hull.indices) {
                val (x1, y1) = hull[index]
                val (x2, y2) = hull[(index + 1) % hull.size]
                for (y in max(0, min(y1, y2)) until min(photo.height, max(y1, y2))) {
                    val x = (x1 + (x2 - x1).toDouble() * (y + 0.5 - y1) / (y2 - y1)).toInt().coerceIn(0, photo.width)
                    lefts[y] = min(lefts[y], x)
                    rights[y] = max(rights[y], x)
                }
            }
            // The edge itself, torn or in the shadow of the paper, looks like a line of letters. Nothing is printed that far out.
            for (y in lefts.indices) {
                if (lefts[y] > 0) lefts[y] += cell
                if (rights[y] < photo.width) rights[y] -= cell
            }
            var top = (0 until photo.height).first { lefts[it] < rights[it] }
            var bottom = (0 until photo.height).last { lefts[it] < rights[it] } + 1
            if (top > 0) top = min(top + cell, bottom - 1)
            if (bottom < photo.height) bottom = max(bottom - cell, top + 1)
            return PaperSheet(cell, light, lefts, rights, top, bottom)
        }

        /** Andrew's chain of the outermost points. */
        private fun hull(points: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
            val sorted = points.distinct().sortedWith(compareBy({ it.first }, { it.second }))

            fun half(ordered: List<Pair<Int, Int>>): List<Pair<Int, Int>> {
                val chain = mutableListOf<Pair<Int, Int>>()
                for (point in ordered) {
                    while (chain.size > 1 && turnsRight(chain[chain.size - 2], chain.last(), point)) chain.removeLast()
                    chain += point
                }
                return chain.dropLast(1)
            }
            return half(sorted) + half(sorted.reversed())
        }

        private fun turnsRight(
            a: Pair<Int, Int>,
            b: Pair<Int, Int>,
            c: Pair<Int, Int>,
        ): Boolean =
            (b.first - a.first).toLong() * (c.second - a.second) - (b.second - a.second).toLong() * (c.first - a.first) <= 0
    }
}
