package masroof.service.http

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import masroof.service.contract.Contract
import java.io.InputStream
import java.util.Properties

/** The contract itself, and as a page where people can read it and try it out: /api/docs. */
fun Route.docs(contract: Contract) {
    get("/openapi.yaml") { call.respondText(contract.text, ContentType.parse("application/yaml")) }
    get("/docs") {
        call.response.header(
            "Content-Security-Policy",
            "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:",
        )
        call.respondText(PAGE, ContentType.Text.Html)
    }
    get("/docs/start.js") { call.respondText(START, ContentType.Text.JavaScript) }
    get("/docs/swagger-ui.css") { call.respondSwagger("swagger-ui.css", ContentType.Text.CSS) }
    get("/docs/swagger-ui-bundle.js") { call.respondSwagger("swagger-ui-bundle.js", ContentType.Text.JavaScript) }
}

/** Not as static files of Ktor: it takes the folder for a package and makes slashes of the dots in the version. */
private suspend fun ApplicationCall.respondSwagger(
    file: String,
    type: ContentType,
) {
    val bytes = withContext(Dispatchers.IO) { resource("$swagger/$file").use(InputStream::readBytes) }
    response.header(HttpHeaders.CacheControl, "public, max-age=86400")
    respondBytes(bytes, type)
}

private val swagger: String by lazy {
    val about = Properties()
    resource("/META-INF/maven/org.webjars/swagger-ui/pom.properties").use(about::load)
    "/META-INF/resources/webjars/swagger-ui/${about.getProperty("version")}"
}

private fun resource(path: String): InputStream =
    checkNotNull(Contract::class.java.getResourceAsStream(path)) {
        "$path is missing"
    }

private val PAGE =
    """
    <!doctype html>
    <html lang="en">
    <head>
      <meta charset="utf-8">
      <meta name="viewport" content="width=device-width">
      <title>Masroof API</title>
      <link rel="stylesheet" href="docs/swagger-ui.css">
    </head>
    <body>
      <div id="contract"></div>
      <script src="docs/swagger-ui-bundle.js"></script>
      <script src="docs/start.js"></script>
    </body>
    </html>
    """.trimIndent()

private const val START = """SwaggerUIBundle({ url: "openapi.yaml", dom_id: "#contract", deepLinking: true });"""
