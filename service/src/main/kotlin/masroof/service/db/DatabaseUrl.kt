package masroof.service.db

import java.net.URI
import java.net.URLDecoder

/** Hosting services give one DATABASE_URL (postgresql://user:password@host/name); JDBC wants three values. */
data class DatabaseUrl(
    val jdbc: String,
    val user: String?,
    val password: String?,
) {
    companion object {
        fun parse(url: String): DatabaseUrl {
            if (url.startsWith("jdbc:")) return DatabaseUrl(url, null, null)
            val uri = URI.create(url)
            require(uri.scheme in setOf("postgres", "postgresql") && !uri.host.isNullOrBlank()) {
                "DATABASE_URL must look like postgresql://user:password@host/name"
            }
            val port = if (uri.port == -1) "" else ":${uri.port}"
            // libpq calls it channel_binding, the Java driver channelBinding.
            val query = uri.rawQuery?.let { "?" + it.replace("channel_binding=", "channelBinding=") }.orEmpty()
            val login = uri.rawUserInfo?.split(":", limit = 2).orEmpty()
            return DatabaseUrl(
                jdbc = "jdbc:postgresql://${uri.host}$port${uri.path}$query",
                user = login.getOrNull(0)?.let(::decode),
                password = login.getOrNull(1)?.let(::decode),
            )
        }

        private fun decode(text: String): String = URLDecoder.decode(text.replace("+", "%2B"), Charsets.UTF_8)
    }
}
