package masroof.service.card

import masroof.service.Part
import masroof.service.api.SettleRequest
import masroof.service.api.SpendingScope
import masroof.service.api.TransactionActionRequest
import masroof.service.db.Store
import masroof.service.http.ok
import org.koin.dsl.module

/** Company cards: what was paid with them, which receipt belongs to it, and what was private. */
val cardPart =
    Part(
        module =
            module {
                single { CardFeed(get()) }
                single { Cards(get()) }
                single { CardActions(get(), get()) }
                single { Repayments(get()) }
            },
        operations = { koin ->
            val store = koin.get<Store>()
            val cards = koin.get<Cards>()
            val actions = koin.get<CardActions>()
            val repayments = koin.get<Repayments>()

            on("listCards") { ok(store.read { cards.list(this, caller) }) }
            on("listTransactions") {
                val filter =
                    TransactionFilter(
                        scope = choice<SpendingScope>("scope") ?: SpendingScope.mine,
                        cardId = uuid("cardId"),
                        state = choice("state"),
                        suggested = flag("suggested"),
                        from = day("from"),
                        to = day("to"),
                        words = text("q"),
                    )
                ok(store.read { cards.transactions(this, caller, filter, page, limit) })
            }
            on("getTransaction") { ok(store.read { cards.transaction(this, caller, pathId) }) }
            on("actOnTransaction") {
                val wanted = body<TransactionActionRequest>()
                once { ok(actions.act(this, caller, pathId, wanted)) }
            }
            on("listRepayments") { ok(store.read { repayments.list(this, caller, choice("state"), page, limit) }) }
            on("settleRepayment") {
                val wanted = body<SettleRequest>()
                once { ok(repayments.settle(this, caller, pathId, wanted)) }
            }
        },
    )
