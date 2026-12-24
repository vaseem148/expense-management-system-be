package masroof.service.payment

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpHeaders
import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.service.Reply
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.again
import masroof.service.api.Activity
import masroof.service.api.ActivityKind
import masroof.service.api.Claim
import masroof.service.api.FieldProblemCode
import masroof.service.api.Home
import masroof.service.api.NewPayment
import masroof.service.api.Page
import masroof.service.api.PayableList
import masroof.service.api.Payment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentActionRequest
import masroof.service.api.PaymentState
import masroof.service.api.PaymentSummary
import masroof.service.api.ProblemCode
import masroof.service.api.Tally
import masroof.service.claim
import masroof.service.collects
import masroof.service.db.ClaimTable
import masroof.service.db.PersonTable
import masroof.service.db.Store
import masroof.service.does
import masroof.service.handsIn
import masroof.service.isFine
import masroof.service.owes
import masroof.service.ride
import masroof.service.service
import masroof.service.shouldComplain
import masroof.service.spends
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

class PaymentTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "approved claims are paid person by person, and are paid once" {
            service(TestDatabase.create()) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val tomas = karim.colleague(Role.admin)
                val one = karim.approved(4_200)
                val two = karim.approved(3_000, shop = "Hala")
                val his = tomas.approved(4_900)
                karim.handsIn(ride(shop = "Not approved yet"))

                val ready = meera.ready()
                ready.items.map { it.person.id } shouldContainExactly listOf(karim.id, tomas.id)
                ready.items.first().let {
                    it.claims.map { claim -> claim.claim.id } shouldContainExactly listOf(one.id, two.id)
                    it.gross shouldBe Money.aed(7_200)
                    it.deducted shouldBe Money.aed(0)
                    it.net shouldBe Money.aed(7_200)
                    it.problem.shouldBeNull()
                }
                ready.total shouldBe Money.aed(12_100)

                val batch = meera.pays(one.id, two.id, his.id)
                batch.number shouldBe "P-2026-0001"
                batch.state shouldBe PaymentState.ready
                batch.total shouldBe Money.aed(12_100)
                batch.createdBy.id shouldBe meera.id
                batch.actions shouldContainExactlyInAnyOrder listOf(PaymentAction.paid, PaymentAction.cancel)
                batch.lines.map { it.person.id } shouldContainExactly listOf(karim.id, tomas.id)
                batch.lines.first().let {
                    it.ibanEnd shouldBe "0202"
                    it.claims.map { claim -> claim.id } shouldContainExactly listOf(one.id, two.id)
                }
                meera.ready().items.shouldBeEmpty()
                karim.claim(one.id).let {
                    it.state shouldBe ClaimState.in_payment
                    it.payment.shouldNotBeNull().number shouldBe batch.number
                    it.history.last().kind shouldBe HistoryKind.in_payment
                }
                meera.post("/payments", NewPayment(listOf(one.id))).problem.code shouldBe ProblemCode.wrong_state

                val paid = meera.closes(batch, PaymentAction.paid, on = "2026-12-24")
                paid.state shouldBe PaymentState.paid
                paid.paidOn shouldBe LocalDate(2026, 12, 24)
                paid.actions.shouldBeEmpty()
                karim.claim(one.id).let {
                    it.state shouldBe ClaimState.paid
                    it.payment.shouldNotBeNull().paidOn shouldBe LocalDate(2026, 12, 24)
                    it.history.last().kind shouldBe HistoryKind.paid
                }
                karim.home().mine.paid shouldBe Tally(2, Money.aed(7_200))
                meera.closing(paid, PaymentAction.cancel, reason = "Too late").problem.code shouldBe ProblemCode.wrong_state

                // What happened, for finance: both steps, the newest first.
                val feed =
                    meera
                        .get("/activity?limit=2")
                        .isFine()
                        .body<Page<Activity>>()
                        .items
                feed.map { it.kind } shouldContainExactly listOf(ActivityKind.payment_paid, ActivityKind.payment_created)
                feed.map { it.about }.distinct() shouldContainExactly listOf(batch.number)
                feed.first().amount shouldBe Money.aed(12_100)
            }
        }

        "a cancelled batch gives its claims back, and they can be paid with the next one" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val claim = karim.approved(4_200)
                val first = meera.pays(claim.id)
                meera.closing(first, PaymentAction.cancel, reason = " ").shouldComplain("reason", FieldProblemCode.too_short)
                val cancelled = meera.closes(first, PaymentAction.cancel, reason = "Wrong month")
                cancelled.state shouldBe PaymentState.cancelled
                cancelled.cancelReason shouldBe "Wrong month"
                karim.claim(claim.id).let {
                    it.state shouldBe ClaimState.approved
                    it.payment.shouldBeNull()
                    it.history.last().kind shouldBe HistoryKind.payment_cancelled
                    it.history.last().text shouldBe "Wrong month"
                }
                // Its file must not go to the bank any more: the claims come into the next one.
                meera.get("/payments/${first.id}/csv").problem.code shouldBe ProblemCode.wrong_state
                meera.pays(claim.id).total shouldBe Money.aed(4_200)
            }
        }

        "what somebody owes is kept back, the oldest first and never more than they get" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                karim.owes(1_000, since = clock.now() - 2.days)
                karim.owes(5_000, since = clock.now() - 1.days)
                karim.home().mine.owed shouldBe Tally(2, Money.aed(6_000))
                val small = karim.approved(4_200)
                meera.ready().items.single().let {
                    it.gross shouldBe Money.aed(4_200)
                    it.deducted shouldBe Money.aed(4_200)
                    it.net shouldBe Money.aed(0)
                }
                val batch = meera.pays(small.id)
                batch.total shouldBe Money.aed(0)
                karim.home().mine.owed shouldBe Tally(1, Money.aed(1_800))

                // Cancelled: everything is owed again, as if nothing had happened.
                meera.closes(batch, PaymentAction.cancel, reason = "Wrong month")
                karim.home().mine.owed shouldBe Tally(2, Money.aed(6_000))
                val more = karim.approved(4_800, shop = "Hala")
                val both = meera.pays(small.id, more.id)
                both.lines.single().let {
                    it.gross shouldBe Money.aed(9_000)
                    it.deducted shouldBe Money.aed(6_000)
                    it.net shouldBe Money.aed(3_000)
                }
                karim.home().mine.owed shouldBe Tally(0, Money.aed(0))
                meera.closes(both, PaymentAction.paid, on = "2026-12-24")
                karim.home().mine.owed shouldBe Tally(0, Money.aed(0))
            }
        }

        "the file for the bank pays exactly what the batch says" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val tomas = karim.colleague(Role.admin)
                val noura = karim.colleague(Role.manager)
                store.renames(karim, "=cmd|' /C calc'!A0")
                store.renames(tomas, "Novak, Tomas")
                noura.owes(4_000)
                tomas.owes(500)
                val hers = noura.approvedByFinance(meera, 4_000)
                val batch = meera.pays(karim.approved(4_205).id, tomas.approved(3_000).id, hers.id)
                batch.lines.size shouldBe 3

                val file = meera.get("/payments/${batch.id}/csv")
                file.headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "masroof-${batch.number}.csv"
                file.bytes.take(3) shouldContainExactly listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
                val text = file.text.removePrefix("\uFEFF")
                text shouldEndWith "\r\n"
                val lines = text.trimEnd().split("\r\n")
                lines.first() shouldBe "Beneficiary Name,Beneficiary IBAN,Amount,Currency,Reference,Purpose"
                // Noura gets nothing after what she owes: a bank refuses a line with zero.
                lines.size shouldBe 3
                text shouldNotContain "Noura"
                val karims = lines.single { "AE270330000010000000202" in it }
                karims shouldContain "'=cmd|"
                karims shouldContain ",42.05,AED,${batch.number},"
                val tomass = lines.single { "AE700330000010000000204" in it }
                tomass shouldContain "\"Novak, Tomas\""
                // 30.00 without the 5.00 that he owes.
                tomass shouldContain ",25.00,AED,"
                val sum =
                    lines.drop(1).sumOf {
                        it
                            .substringAfter(",AE")
                            .split(",")[1]
                            .replace(".", "")
                            .toLong()
                    }
                sum shouldBe batch.total.amount
            }
        }

        "a later change of the person does not change a file that is at the bank" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val batch = meera.pays(karim.approved(4_200).id)
                val before = meera.get("/payments/${batch.id}/csv").text
                store.write { PersonTable.update({ PersonTable.id eq karim.id }) { it[iban] = "AE540330000010000000201" } }
                store.renames(karim, "Somebody Else")
                meera.get("/payments/${batch.id}/csv").text shouldBe before
            }
        }

        "who cannot be paid is said before and after pressing" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val noura = karim.colleague(Role.manager)
                val claim = karim.approved(4_200)
                val hers = meera.approved(4_300)
                store.write { PersonTable.update({ PersonTable.id eq karim.id }) { it[iban] = null } }
                meera.ready().let {
                    it.items.associate { due -> due.person.id to due.problem } shouldBe
                        mapOf(karim.id to ProblemCode.iban_missing, meera.id to ProblemCode.own_claim)
                    it.total shouldBe Money.aed(0)
                }
                // Her start page does not promise what the button would refuse.
                meera
                    .home()
                    .finance
                    .shouldNotBeNull()
                    .toPay shouldBe Tally(0, Money.aed(0))
                meera.post("/payments", NewPayment(listOf(claim.id))).problem.let {
                    it.code shouldBe ProblemCode.iban_missing
                    it.details.shouldNotBeNull().personIds shouldBe listOf(karim.id)
                }
                meera.post("/payments", NewPayment(listOf(hers.id))).problem.code shouldBe ProblemCode.own_claim
                // Somebody else in the company can pay her.
                karim.colleague(Role.admin).pays(hers.id).total shouldBe Money.aed(4_300)
                for (nobody in listOf(karim, noura)) {
                    nobody.get("/payments/ready").problem.code shouldBe ProblemCode.forbidden
                    nobody.post("/payments", NewPayment(listOf(claim.id))).problem.code shouldBe ProblemCode.forbidden
                }
                val waiting = karim.handsIn(ride(shop = "Hala"))
                meera.post("/payments", NewPayment(listOf(waiting.id))).problem.code shouldBe ProblemCode.wrong_state
                meera
                    .post(
                        "/payments",
                        NewPayment(listOf(Uuid.random())),
                    ).shouldComplain("claimIds[0]", FieldProblemCode.does_not_exist)
            }
        }

        "the bank has paid on a day that was, and not before the batch was made" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val batch = meera.pays(karim.approved(4_200).id)
                meera.closing(batch, PaymentAction.paid).shouldComplain("paidOn", FieldProblemCode.required)
                meera.closing(batch, PaymentAction.paid, on = "2026-12-25").shouldComplain("paidOn", FieldProblemCode.in_future)
                meera.closing(batch, PaymentAction.paid, on = "2026-12-23").shouldComplain("paidOn", FieldProblemCode.too_small)
                meera
                    .post(
                        "/payments/${batch.id}/actions",
                        PaymentActionRequest(PaymentAction.paid, LocalDate(2026, 12, 24), "", 7),
                    ).problem.code shouldBe ProblemCode.stale
                clock.advance(5.days)
                meera.again().closes(batch, PaymentAction.paid, on = "2026-12-28").paidOn shouldBe LocalDate(2026, 12, 28)
            }
        }

        "batches are listed, the newest first, and another visitor sees none of them" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val first = meera.pays(karim.approved(4_200).id)
                clock.advance(1.minutes)
                val second = meera.pays(karim.approved(4_300, shop = "Hala").id)
                meera.closes(first, PaymentAction.paid, on = "2026-12-24")
                meera.batches().map { it.id } shouldContainExactly listOf(second.id, first.id)
                meera.batches("state=paid").single().let {
                    it.id shouldBe first.id
                    it.people shouldBe 1
                    it.total shouldBe Money.aed(4_200)
                }
                meera.batches("state=cancelled").shouldBeEmpty()
                val stranger = visitor(Role.finance)
                stranger.batches().shouldBeEmpty()
                stranger.get("/payments/${first.id}").problem.code shouldBe ProblemCode.not_found
                stranger.get("/payments/${first.id}/csv").problem.code shouldBe ProblemCode.not_found
                stranger.closing(second, PaymentAction.cancel, reason = "Mine now").problem.code shouldBe ProblemCode.not_found
            }
        }

        "a batch pays everything that it was told to pay, also more than the list shows of one person" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val first = karim.approved(1_000)
                store.approvedAgain(first, times = 100)
                val all =
                    store.read {
                        ClaimTable.select(ClaimTable.id).where { ClaimTable.ownerId eq karim.id }.map { it[ClaimTable.id] }
                    }
                meera
                    .ready()
                    .items
                    .single()
                    .claims.size shouldBe 100
                val batch = meera.pays(*all.toTypedArray())
                batch.lines
                    .single()
                    .claims.size shouldBe 101
                batch.total shouldBe Money.aed(101_000)
            }
        }

        "only what was paid with own money is paid back" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn(ride(4_200), ride(3_000, shop = "Hala", paidWith = PaidWith.company_card))
                noura
                    .does(ClaimAction.approve, claim.id)
                    .isFine()
                    .body<Claim>()
                    .payable shouldBe Money.aed(4_200)
                karim.home().mine.payable shouldBe Tally(1, Money.aed(4_200))
                meera.pays(claim.id).total shouldBe Money.aed(4_200)
            }
        }
    })

private suspend fun Visitor.approved(
    fils: Long,
    shop: String = "Careem",
): Claim {
    val claim = handsIn(ride(fils, shop = shop))
    return colleague(Role.manager).does(ClaimAction.approve, claim.id).isFine().body()
}

/** The claim of the manager herself: nobody is above her, so finance decides. */
private suspend fun Visitor.approvedByFinance(
    finance: Visitor,
    fils: Long,
): Claim {
    val claim = collects(spends(ride(fils)))
    does(ClaimAction.submit, claim.id).isFine()
    return finance.does(ClaimAction.approve, claim.id).isFine().body()
}

private suspend fun Visitor.ready(): PayableList = get("/payments/ready").isFine().body()

private suspend fun Visitor.pays(vararg claims: Uuid): Payment = post("/payments", NewPayment(claims.asList())).isFine(201).body()

private suspend fun Visitor.closing(
    batch: Payment,
    action: PaymentAction,
    on: String? = null,
    reason: String = "",
): Reply = post("/payments/${batch.id}/actions", PaymentActionRequest(action, on?.let(LocalDate::parse), reason, batch.version))

private suspend fun Visitor.closes(
    batch: Payment,
    action: PaymentAction,
    on: String? = null,
    reason: String = "",
): Payment = closing(batch, action, on, reason).isFine().body()

private suspend fun Visitor.batches(query: String = ""): List<PaymentSummary> =
    get("/payments?$query").isFine().body<Page<PaymentSummary>>().items

private suspend fun Visitor.home(): Home = get("/home").isFine().body()

private suspend fun Store.renames(
    who: Visitor,
    to: String,
) {
    write { PersonTable.update({ PersonTable.id eq who.id }) { it[name] = to } }
}

/** The same approved claim with its expense many times more, straight into the database. */
private suspend fun Store.approvedAgain(
    claim: Claim,
    times: Int,
) = write {
    exec(
        """
        insert into claim
        select (jsonb_populate_record(null::claim, to_jsonb(c) || jsonb_build_object('id', uuidv7(), 'number', 'C-2026-' || (90000 + n)))).*
        from claim c, generate_series(1, $times) n where c.id = '${claim.id}'
        """.trimIndent(),
    )
    exec(
        """
        insert into expense
        select (jsonb_populate_record(null::expense, to_jsonb(e) || jsonb_build_object('id', uuidv7(), 'claim_id', c.id))).*
        from expense e, claim c where e.claim_id = '${claim.id}' and c.owner_id = e.owner_id and c.id <> e.claim_id
        """.trimIndent(),
    )
}
