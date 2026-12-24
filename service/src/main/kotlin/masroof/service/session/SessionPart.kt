package masroof.service.session

import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.renderSetCookieHeader
import io.ktor.server.request.header
import masroof.service.Config
import masroof.service.Part
import masroof.service.account.Passwords
import masroof.service.api.Client
import masroof.service.api.ProblemCode
import masroof.service.api.RefreshRequest
import masroof.service.api.Session
import masroof.service.http.Answer
import masroof.service.http.Request
import masroof.service.http.nothing
import masroof.service.http.ok
import masroof.service.http.refuse
import org.koin.dsl.module
import kotlin.time.Clock

/** Signing in, staying signed in, signing out. */
val sessionPart =
    Part(
        module =
            module {
                single { AccessTokens(get<Config>().jwtSecret, get()) }
                single { Sessions(get(), get(), get()) }
                single { Passwords() }
                single { SignIns(get(), get(), get(), get(), get(), get(), get(), get<Config>().demo) }
                single { MeReader(get(), get()) }
                single { SessionAnswers(get(), get(), get()) }
            },
        operations = { koin ->
            val signIns = koin.get<SignIns>()
            val sessions = koin.get<Sessions>()
            val answers = koin.get<SessionAnswers>()

            on("signInToDemo") {
                answers.checkOrigin(this)
                answers.signedIn(this, signIns.signInToDemo(body(), address))
            }
            on("signIn") {
                answers.checkOrigin(this)
                answers.signedIn(this, signIns.signIn(body(), address))
            }
            on("refreshSession") {
                answers.checkOrigin(this)
                answers.signedIn(this, sessions.refresh(answers.tokenOf(this)))
            }
            on("signOut") {
                answers.checkOrigin(this)
                sessions.end(answers.tokenOf(this))
                answers.dropCookie(this)
                nothing()
            }
            on("getMe") { ok(koin.get<MeReader>().me(caller.id)) }
        },
    )

/** How a session travels: to a browser as a cookie that no script can read, to a phone in the answer. */
class SessionAnswers(
    private val config: Config,
    private val clock: Clock,
    private val me: MeReader,
) {
    private val homes = (config.webOrigins + config.publicUrl).map { it.trimEnd('/') }.toSet()

    /** A browser says from which page a request comes. Pages of others get no session, even if a browser forgot about SameSite. */
    fun checkOrigin(request: Request) {
        val origin = request.call.request.header(HttpHeaders.Origin) ?: return
        if (origin !in homes) refuse(ProblemCode.forbidden)
    }

    fun tokenOf(request: Request): String? =
        request.body<RefreshRequest>().refreshToken ?: request.call.request.cookies[COOKIE, CookieEncoding.RAW]

    suspend fun signedIn(
        request: Request,
        tokens: Tokens,
    ): Answer {
        val isBrowser = tokens.client == Client.web
        if (isBrowser) setCookie(request, tokens.refresh, (tokens.endsAt - clock.now()).inWholeSeconds.toInt())
        return ok(
            Session(
                accessToken = tokens.access,
                expiresIn = AccessTokens.LIFE.inWholeSeconds.toInt(),
                refreshToken = if (isBrowser) null else tokens.refresh,
                me = me.me(tokens.personId),
            ),
        )
    }

    fun dropCookie(request: Request) = setCookie(request, "", 0)

    private fun setCookie(
        request: Request,
        value: String,
        seconds: Int,
    ) {
        val cookie =
            renderSetCookieHeader(
                name = COOKIE,
                value = value,
                encoding = CookieEncoding.RAW,
                maxAge = seconds,
                path = "/api/auth",
                secure = config.cookieSecure,
                httpOnly = true,
                extensions = mapOf("SameSite" to "Strict"),
                // Otherwise Ktor adds a word about the encoding that only Ktor understands.
                includeEncoding = false,
            )
        request.call.response.headers
            .append(HttpHeaders.SetCookie, cookie)
    }

    private companion object {
        const val COOKIE = "masroof_refresh"
    }
}
