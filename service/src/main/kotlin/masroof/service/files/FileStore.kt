package masroof.service.files

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import masroof.service.db.Store
import masroof.service.db.StoredFileTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.toKotlinInstant

/** The files of one receipt. A picture has no original: what the camera sent is not kept. */
enum class FilePart(
    val fileName: String,
) {
    small("small.jpg"),
    large("large.jpg"),
    original("original.pdf"),
}

/**
 * Where the files of receipts lie. All parts of a receipt have the same [key][put]; it is made anew for every upload and never written
 * twice.
 *
 * Files and rows cannot be changed in one step. So a file is written before its row is there and deleted after its row is gone; what is
 * left over when the program dies in between is found by [unused].
 */
interface FileStore {
    suspend fun put(
        key: String,
        parts: Map<FilePart, ByteArray>,
    )

    suspend fun get(
        key: String,
        part: FilePart,
    ): ByteArray?

    suspend fun delete(keys: Collection<String>)

    /** Keys of files that were written before this moment. */
    suspend fun writtenBefore(moment: Instant): List<String>
}

/** In the database: for a small installation whose server has no disk that lasts. */
class DatabaseFiles(
    private val store: Store,
    private val clock: Clock,
) : FileStore {
    override suspend fun put(
        key: String,
        parts: Map<FilePart, ByteArray>,
    ) = store.write {
        for ((part, content) in parts) {
            StoredFileTable.insert {
                it[StoredFileTable.key] = "$key/${part.fileName}"
                it[bytes] = content
                it[createdAt] = clock.now()
            }
        }
    }

    override suspend fun get(
        key: String,
        part: FilePart,
    ): ByteArray? =
        store.read {
            StoredFileTable
                .select(StoredFileTable.bytes)
                .where { StoredFileTable.key eq "$key/${part.fileName}" }
                .singleOrNull()
                ?.get(StoredFileTable.bytes)
        }

    override suspend fun delete(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val all = keys.flatMap { key -> FilePart.entries.map { "$key/${it.fileName}" } }
        store.write { StoredFileTable.deleteWhere { StoredFileTable.key inList all } }
    }

    override suspend fun writtenBefore(moment: Instant): List<String> =
        store.read {
            StoredFileTable
                .select(StoredFileTable.key)
                .where { StoredFileTable.createdAt less moment }
                .map { it[StoredFileTable.key].substringBeforeLast('/') }
                .distinct()
        }
}

/** In a folder of the server. */
class FolderFiles(
    private val root: Path,
) : FileStore {
    override suspend fun put(
        key: String,
        parts: Map<FilePart, ByteArray>,
    ) = withContext(Dispatchers.IO) {
        val folder = folderOf(key)
        Files.createDirectories(folder)
        for ((part, content) in parts) {
            // Under another name first: whoever reads finds the whole file or none.
            val unfinished = Files.createTempFile(folder, "new", ".tmp")
            Files.write(unfinished, content)
            Files.move(unfinished, folder.resolve(part.fileName), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    override suspend fun get(
        key: String,
        part: FilePart,
    ): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                Files.readAllBytes(folderOf(key).resolve(part.fileName))
            } catch (_: NoSuchFileException) {
                null
            }
        }

    override suspend fun delete(keys: Collection<String>) =
        withContext(Dispatchers.IO) {
            for (key in keys) folderOf(key).toFile().deleteRecursively()
        }

    override suspend fun writtenBefore(moment: Instant): List<String> =
        withContext(Dispatchers.IO) {
            if (!Files.isDirectory(root)) return@withContext emptyList()
            Files.list(root).use { folders ->
                folders
                    .filter { Files.isDirectory(it) && Files.getLastModifiedTime(it).toInstant().toKotlinInstant() < moment }
                    .map { it.fileName.toString() }
                    .toList()
            }
        }

    private fun folderOf(key: String): Path {
        require(key.matches(safeKey)) { "$key is no key of a file" }
        return root.resolve(key)
    }

    private companion object {
        /** Keys come from the program, never from a request. This makes sure that it stays like that. */
        val safeKey = Regex("[0-9a-f-]{3,60}")
    }
}
