package masroof.service.http

import io.ktor.http.HttpStatusCode
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Problem
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails

/**
 * Ends a request with a problem of the contract, from wherever it is thrown. Inside a transaction it also undoes everything that
 * the transaction did.
 */
class ProblemException(
    val code: ProblemCode,
    val details: ProblemDetails? = null,
    val errors: List<FieldProblem>? = null,
) : RuntimeException("$code ${errors.orEmpty().joinToString { "${it.field}: ${it.code}" }}", null, false, false) {
    fun toProblem(requestId: String?): Problem =
        Problem(
            type = "https://masroof.example/problems/${code.name.replace('_', '-')}",
            title = code.title,
            status = code.status.value,
            code = code,
            errors = errors,
            details = details,
            requestId = requestId,
        )
}

fun refuse(
    code: ProblemCode,
    details: ProblemDetails? = null,
): Nothing = throw ProblemException(code, details)

/** Fields that the contract allows but that cannot be, such as a day in the future or a category that does not exist. */
fun invalid(errors: List<FieldProblem>): Nothing = throw ProblemException(ProblemCode.invalid, errors = errors)

fun invalid(
    field: String,
    code: FieldProblemCode,
    limit: Long? = null,
): Nothing = invalid(listOf(FieldProblem(field, code, limit)))

/** Somebody was faster: the caller read another version than the one that is there now. */
fun checkVersion(
    wanted: Int,
    current: Int,
) {
    if (wanted != current) refuse(ProblemCode.stale, ProblemDetails(version = current))
}

val ProblemCode.status: HttpStatusCode
    get() =
        when (this) {
            ProblemCode.bad_request -> HttpStatusCode.BadRequest

            ProblemCode.signed_out, ProblemCode.wrong_credentials -> HttpStatusCode.Unauthorized

            ProblemCode.forbidden, ProblemCode.demo_shared -> HttpStatusCode.Forbidden

            ProblemCode.not_found -> HttpStatusCode.NotFound

            ProblemCode.stale, ProblemCode.wrong_state, ProblemCode.own_claim, ProblemCode.already_claimed,
            ProblemCode.already_matched, ProblemCode.receipt_in_use, ProblemCode.stopped_by_rules,
            ProblemCode.justification_needed, ProblemCode.empty_claim, ProblemCode.iban_missing, ProblemCode.email_taken,
            ProblemCode.manager_needed, ProblemCode.last_admin, ProblemCode.demo_off,
            -> HttpStatusCode.Conflict

            ProblemCode.too_large -> HttpStatusCode.PayloadTooLarge

            ProblemCode.wrong_media -> HttpStatusCode.UnsupportedMediaType

            ProblemCode.invalid, ProblemCode.unreadable_file, ProblemCode.key_reused -> HttpStatusCode.UnprocessableEntity

            ProblemCode.too_many_requests -> HttpStatusCode.TooManyRequests

            ProblemCode.internal -> HttpStatusCode.InternalServerError

            ProblemCode.database_down -> HttpStatusCode.ServiceUnavailable
        }

/** For developers. The app makes its own sentence from the code, in the language of the person. */
private val ProblemCode.title: String
    get() =
        when (this) {
            ProblemCode.bad_request -> "The body is not JSON"
            ProblemCode.signed_out -> "There is no valid access token"
            ProblemCode.wrong_credentials -> "E-mail or password is wrong"
            ProblemCode.forbidden -> "This role may not do that"
            ProblemCode.demo_shared -> "This belongs to the shared demo company and cannot be changed"
            ProblemCode.not_found -> "There is nothing here"
            ProblemCode.stale -> "Somebody was faster: read it again"
            ProblemCode.wrong_state -> "This is not possible in this state"
            ProblemCode.own_claim -> "Nobody decides or pays the own claim"
            ProblemCode.already_claimed -> "An expense is in another claim"
            ProblemCode.already_matched -> "This is matched already"
            ProblemCode.receipt_in_use -> "The receipt belongs to an expense"
            ProblemCode.stopped_by_rules -> "The rules stop this claim"
            ProblemCode.justification_needed -> "A warning needs a justification"
            ProblemCode.empty_claim -> "The claim has no expenses"
            ProblemCode.iban_missing -> "Somebody in the batch has no IBAN"
            ProblemCode.email_taken -> "Another person has this e-mail"
            ProblemCode.manager_needed -> "People report to this person"
            ProblemCode.last_admin -> "There would be no administrator left"
            ProblemCode.demo_off -> "The demo is switched off here"
            ProblemCode.too_large -> "The body is too large"
            ProblemCode.wrong_media -> "This kind of content is not accepted here"
            ProblemCode.invalid -> "Some fields are wrong"
            ProblemCode.unreadable_file -> "The file cannot be read"
            ProblemCode.key_reused -> "The Idempotency-Key was used for something else"
            ProblemCode.too_many_requests -> "Too many requests"
            ProblemCode.internal -> "Something went wrong on our side"
            ProblemCode.database_down -> "The database does not answer"
        }
