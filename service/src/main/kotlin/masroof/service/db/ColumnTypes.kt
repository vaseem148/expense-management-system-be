package masroof.service.db

import kotlinx.serialization.json.Json
import masroof.core.expense.PictureHash
import masroof.service.AppJson
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.api.RowApi
import org.postgresql.util.PGobject
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/** JSON that lies in the database may be older than the program: a field that has gone since is passed over. */
val StoredJson: Json = Json(AppJson) { ignoreUnknownKeys = true }

/** A point in time (`timestamptz`). The timestamp column of Exposed has no time zone, and would shift with the server's. */
fun Table.moment(name: String): Column<Instant> = registerColumn(name, MomentColumnType())

/** An enum whose entries are named like the values of the column. */
inline fun <reified E : Enum<E>> Table.code(name: String): Column<E> = enumerationByName<E>(name, CODE_LENGTH)

/** `bit varying`, so that PostgreSQL can count the bits in which two pictures differ. */
fun Table.pictureHash(name: String): Column<PictureHash> = registerColumn(name, PictureHashColumnType())

const val CODE_LENGTH = 40

private class MomentColumnType : ColumnType<Instant>() {
    override fun sqlType(): String = "TIMESTAMP WITH TIME ZONE"

    override fun readObject(
        rs: RowApi,
        index: Int,
    ): Any? = rs.getObject(index, OffsetDateTime::class.java)

    override fun valueFromDB(value: Any): Instant =
        when (value) {
            is Instant -> value
            is OffsetDateTime -> value.toInstant().toKotlinInstant()
            is java.sql.Timestamp -> value.toInstant().toKotlinInstant()
            else -> error("${value::class} is not a point in time")
        }

    override fun notNullValueToDB(value: Instant): Any = value.toJavaInstant().atOffset(ZoneOffset.UTC)

    override fun nonNullValueToString(value: Instant): String = "'$value'"
}

private class PictureHashColumnType : ColumnType<PictureHash>() {
    override fun sqlType(): String = "BIT VARYING"

    override fun valueFromDB(value: Any): PictureHash =
        when (value) {
            is PictureHash -> value
            is PGobject -> ofBits(value.value.orEmpty())
            is String -> ofBits(value)
            else -> error("${value::class} is not a row of bits")
        }

    override fun notNullValueToDB(value: PictureHash): Any =
        PGobject().apply {
            type = "varbit"
            this.value = bitsOf(value)
        }

    override fun nonNullValueToString(value: PictureHash): String = "B'${bitsOf(value)}'"

    private fun bitsOf(hash: PictureHash): String =
        hash.hex
            .map { it.digitToInt(HEX).toString(2).padStart(BITS_OF_A_DIGIT, '0') }
            .joinToString("")

    private fun ofBits(bits: String): PictureHash =
        PictureHash(bits.chunked(BITS_OF_A_DIGIT).joinToString("") { it.toInt(2).toString(HEX) })

    private companion object {
        const val HEX = 16
        const val BITS_OF_A_DIGIT = 4
    }
}
