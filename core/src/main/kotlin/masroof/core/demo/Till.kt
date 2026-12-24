package masroof.core.demo

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import masroof.core.expense.CategoryCode
import masroof.core.expense.Invoice
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.mulDiv
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.Paper
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedCustomer
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedMerchant
import masroof.core.receipt.PrintedPayment
import masroof.core.receipt.PrintedReceipt
import masroof.core.vat.Vat

/** Something a shop sells. The price is in the smallest unit of the money of the shop, with VAT where the shop charges it. */
internal class Goods(
    val name: String,
    val nameAr: String,
    val price: Long,
)

/** A shop of the demo. All of them are made up; the streets are real. */
internal class Shop(
    val name: String,
    val nameAr: String,
    /** As the bank writes it on the statement of a card. */
    val bank: String,
    val category: CategoryCode,
    val address: String,
    val addressAr: String,
    /** Null: not registered for VAT in the UAE. */
    val trn: String?,
    val goods: List<Goods>,
    val currency: Currency = Currency.AED,
    val country: String = "AE",
    val kind: InvoiceKind = if (trn == null) InvoiceKind.none else InvoiceKind.simplified,
    val paper: Paper = Paper.strip,
    /** How its numbers begin. */
    val prefix: String = "",
)

/** What a till has printed, and what the expense says about it. */
internal class Bill(
    val total: Money,
    val paper: PrintedReceipt,
    val invoice: Invoice,
)

internal object Till {
    /** The company, as it stands on a full tax invoice. */
    val us = PrintedCustomer("Seventh Dune Consulting", "Al Wasl Road, Dubai", "100482917300003")

    /**
     * Adds up and prints. `tip` and `fees` carry no VAT; `service` does. The prices of a page are without VAT and it comes on top, those of a strip
     * have it inside.
     */
    fun print(
        shop: Shop,
        lines: List<PrintedLine>,
        day: LocalDate,
        time: LocalTime,
        number: Int,
        payment: PrintedPayment,
        service: List<PrintedLine> = emptyList(),
        withoutVat: List<PrintedLine> = emptyList(),
        showsTrn: Boolean = true,
    ): Bill {
        val charged = lines.sumOf(PrintedLine::total) + service.sumOf(PrintedLine::total)
        val sum = Money(charged, shop.currency)
        val isOnTop = shop.kind == InvoiceKind.full
        val vat =
            if (shop.trn == null) {
                null
            } else if (isOnTop) {
                Vat.onTop(sum)
            } else {
                Vat.included(sum)
            }
        val onTop = vat?.takeIf { isOnTop } ?: Money.zero(shop.currency)
        val total = sum + onTop + Money(withoutVat.sumOf(PrintedLine::total), shop.currency)
        val printed = shop.prefix + number
        return Bill(
            total,
            PrintedReceipt(
                merchant =
                    PrintedMerchant(
                        name = shop.name,
                        nameAr = shop.nameAr.ifEmpty { null },
                        address = shop.address,
                        addressAr = shop.addressAr.ifEmpty { null },
                        trn = shop.trn?.takeIf { showsTrn },
                    ),
                day = day,
                total = total.amount,
                lines = lines,
                time = time,
                number = printed,
                kind = shop.kind,
                currency = shop.currency.name,
                charges = service + withoutVat,
                net = vat?.let { (if (isOnTop) sum else sum - it).amount },
                vat = vat?.amount,
                payment = payment,
                customer = if (isOnTop) us else null,
                language = if (shop.nameAr.isEmpty()) PaperLanguage.english else PaperLanguage.both,
                paper = shop.paper,
            ),
            Invoice(shop.kind, printed, shop.trn?.takeIf { showsTrn }.orEmpty(), vat),
        )
    }

    /** What `people` order until it costs about `each` for each of them: everybody something, then things for the table. */
    fun order(
        dice: Dice,
        shop: Shop,
        people: Int,
        each: Long,
    ): List<PrintedLine> {
        val wanted = each * people
        val counts = LinkedHashMap<Goods, Int>()
        var sum = 0L
        var tries = 0
        while (sum < wanted && tries < 60) {
            tries++
            val goods = dice.one(shop.goods)
            val room = ((wanted - sum) / goods.price).toInt()
            if (room == 0 && sum > 0 && tries < 50) continue
            val count = if (room <= 1) 1 else dice.between(1, minOf(room, people))
            counts.merge(goods, count, Int::plus)
            sum += goods.price * count
            if (wanted - sum < shop.goods.minOf(Goods::price)) break
        }
        return counts.map { (goods, count) -> PrintedLine(goods.name, goods.price * count, goods.nameAr.ifEmpty { null }, count) }
    }

    /** `percent` of a sum, to the nearest fils. */
    fun percent(
        of: Long,
        percent: Long,
    ): Long = mulDiv(of, percent, 100)
}
