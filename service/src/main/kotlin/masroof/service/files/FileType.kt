package masroof.service.files

/** What people may send. The names are those of the contract. */
enum class FileType(
    val mediaType: String,
) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    PDF("application/pdf"),
    ;

    companion object {
        /** The first bytes decide; the name of a file and what a browser says about it can be anything. */
        fun of(bytes: ByteArray): FileType? =
            when {
                bytes.startsWith(0xFF, 0xD8, 0xFF) -> JPEG
                bytes.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
                bytes.startsWith('%'.code, 'P'.code, 'D'.code, 'F'.code, '-'.code) -> PDF
                else -> null
            }

        private fun ByteArray.startsWith(vararg expected: Int): Boolean =
            size >= expected.size && expected.withIndex().all { (index, value) -> this[index].toInt() and 0xFF == value }
    }
}

/** Why a file is not taken. [code] and [limit] are those of the contract. */
class RefusedFile(
    val code: Code,
    val limit: Long? = null,
    cause: Throwable? = null,
) : Exception("$code${limit?.let { " (limit $it)" } ?: ""}", cause) {
    enum class Code { too_large, wrong_media, unreadable_file }
}
