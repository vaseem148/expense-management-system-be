package masroof.core.expense

/**
 * What a picture looks like, in a few bits (as hexadecimal digits): the same photo in another size or compression has nearly the same bits.
 * How many bits there are is decided where pictures are read; only hashes of the same length can be compared.
 */
@JvmInline
value class PictureHash(
    val hex: String,
) {
    init {
        require(hex.isNotEmpty() && hex.all { it in '0'..'9' || it in 'a'..'f' }) { "a hash has the digits 0-9 and a-f" }
    }

    val bits: Int get() = hex.length * 4

    /** How many bits differ; null when the two were not made in the same way. */
    fun distance(other: PictureHash): Int? =
        if (other.hex.length !=
            hex.length
        ) {
            null
        } else {
            hex.indices.sumOf { (hex[it].digitToInt(16) xor other.hex[it].digitToInt(16)).countOneBits() }
        }
}
