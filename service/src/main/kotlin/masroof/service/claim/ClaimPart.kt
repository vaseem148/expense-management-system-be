package masroof.service.claim

import masroof.service.Part
import masroof.service.api.ApproveTogether
import masroof.service.api.ClaimActionRequest
import masroof.service.api.NewClaim
import masroof.service.api.NewComment
import masroof.service.api.ProblemCode
import masroof.service.db.Store
import masroof.service.expense.scope
import masroof.service.expense.sight
import masroof.service.http.ProblemException
import masroof.service.http.created
import masroof.service.http.nothing
import masroof.service.http.ok
import org.koin.dsl.module

/** Claims from the first draft to the decision. */
val claimPart =
    Part(
        module = module { single { Claims(get(), getOrNull() ?: ClaimWatch { _, _ -> }) } },
        operations = { koin ->
            val store = koin.get<Store>()
            val claims = koin.get<Claims>()

            on("listClaims") {
                val filter =
                    ClaimFilter(
                        scope = scope(),
                        state = choice("state"),
                        departmentId = uuid("departmentId"),
                        from = day("from"),
                        to = day("to"),
                        words = text("q"),
                    )
                store.read { ok(ClaimList.page(caller.sight, filter, page, limit)) }
            }
            on("createClaim") {
                val wanted = body<NewClaim>()
                once { created(claims.create(this, caller.sight, wanted)) }
            }
            on("getClaim") { store.read { ok(claims.show(this, caller.sight, pathId)) } }
            on("updateClaim") { store.write { ok(claims.update(this, caller.sight, pathId, body())) } }
            on("deleteClaim") {
                store.write { claims.delete(this, caller.sight, pathId, number("version")!!) }
                nothing()
            }
            on("actOnClaim") {
                val wanted = body<ClaimActionRequest>()
                try {
                    once { ok(claims.act(this, caller.sight, pathId, wanted)) }
                } catch (refusal: ProblemException) {
                    if (refusal.code in becauseOfFindings) store.write { claims.keepFindings(this, caller.sight, pathId) }
                    throw refusal
                }
            }
            on("commentOnClaim") {
                val wanted = body<NewComment>()
                once { created(claims.comment(this, caller.sight, pathId, wanted.text)) }
            }
            on("listApprovals") { store.read { ok(Approvals.page(this, caller.sight, flag("clean"), page, limit)) } }
            on("approveTogether") {
                val wanted = body<ApproveTogether>()
                once { ok(claims.approveTogether(this, caller.sight, wanted)) }
            }
        },
    )

private val becauseOfFindings = setOf(ProblemCode.stopped_by_rules, ProblemCode.justification_needed)
