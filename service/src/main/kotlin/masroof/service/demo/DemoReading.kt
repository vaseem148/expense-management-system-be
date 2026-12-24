package masroof.service.demo

import masroof.core.demo.DemoExpense
import masroof.core.money.Money
import masroof.core.receipt.PaidHow
import masroof.core.receipt.Paper
import masroof.core.receipt.PrintedReceipt
import masroof.service.api.CategorySuggestion
import masroof.service.api.ReadDay
import masroof.service.api.ReadLine
import masroof.service.api.ReadMoney
import masroof.service.api.ReadText
import masroof.service.api.Reading
import masroof.service.api.ReadingEngine
import masroof.service.api.ReadingOutcome
import masroof.service.api.SuggestionSource

/** What our own reader has made of a receipt of the past: everything that stands on it. */
internal fun readingOf(
    expense: DemoExpense,
    paper: PrintedReceipt,
): Reading {
    val currency = expense.facts.amount.currency
    // A little different for each, but the same every time.
    val chance = Math.floorMod(expense.facts.id.hashCode(), 97)
    val confidence = 90 + chance % 10
    return Reading(
        engine = if (paper.paper == Paper.page) ReadingEngine.pdf_text else ReadingEngine.ocr,
        fallback = null,
        outcome = ReadingOutcome.complete,
        tookMs = if (paper.paper == Paper.page) 40 + chance else 900 + chance * 14,
        merchant = ReadText(paper.merchant.name, confidence, sure = true),
        spentOn = ReadDay(paper.day, 99, sure = true),
        total = ReadMoney(Money(paper.total, currency), confidence, sure = true),
        vat = paper.vat?.let { ReadMoney(Money(it, currency), confidence, sure = true) },
        trn = paper.merchant.trn?.let { ReadText(it, 99, sure = true) },
        invoiceNumber = paper.number?.let { ReadText(it, confidence, sure = true) },
        invoiceKind = paper.kind,
        paidInCash = paper.payment?.let { it.how == PaidHow.cash },
        lines = paper.lines.map { ReadLine(it.text, it.quantity, Money(it.total, currency)) },
        category = expense.facts.category?.let { CategorySuggestion(it.id, SuggestionSource.company_history, 80 + chance % 15) },
    )
}
