package masroof.core.receipt

/** What a row of a receipt is about, as far as its words say it. */
internal enum class RowKind { TOTAL, NET, VAT, CHARGE, TENDERED, CARD, CHANGE, COUNT, NONE }

/**
 * The words on the tills of the UAE, in English and Arabic. A phrase is found when its words follow each other in a row, also when the
 * recogniser took a letter for another one.
 */
internal object Labels {
    private val vocabulary = mutableSetOf<String>()

    private class Phrases(
        vararg texts: String,
    ) {
        val all = texts.map(Letters::words)

        init {
            all.forEach(vocabulary::addAll)
        }
    }

    private val change = Phrases("change", "change due", "refund", "الباقي", "المتبقي", "باقي", "الفكه")
    private val balanceIsChange = Phrases("balance")
    private val balanceIsTotal = Phrases("balance due", "balance payable", "balance to pay")
    private val net =
        Phrases(
            "subtotal",
            "sub total",
            "taxable",
            "total excl",
            "total excluding",
            "total exclusive",
            "total before",
            "total without",
            "total net",
            "amount before",
            "amount excl",
            "amount without",
            "net amount",
            "net value",
            "net sales",
            "excl vat",
            "excluding vat",
            "before vat",
            "before tax",
            "without vat",
            "المجموع الفرعي",
            "المجموع قبل",
            "الاجمالي قبل",
            "المجموع بدون",
            "الاجمالي بدون",
            "قبل الضريبه",
            "بدون الضريبه",
            "غير شامل",
            "الخاضع للضريبه",
            "الخاضعه للضريبه",
        )

    /** Nothing else on a receipt is called like this. */
    private val clearTotal =
        Phrases(
            "grand total",
            "total amount",
            "total due",
            "total payable",
            "total to pay",
            "total bill",
            "total fare",
            "total price",
            "total charged",
            "total incl",
            "total inc",
            "total including",
            "total inclusive",
            "total with vat",
            "total aed",
            "total dhs",
            "total usd",
            "total eur",
            "total gbp",
            "total sar",
            "amount due",
            "amount payable",
            "amount to pay",
            "invoice total",
            "bill total",
            "bill amount",
            "net total",
            "net payable",
            "net to pay",
            "to pay",
            "you paid",
            "you pay",
            "المجموع الكلي",
            "الاجمالي الكلي",
            "المبلغ الاجمالي",
            "المبلغ المستحق",
            "اجمالي الفاتوره",
            "اجمالي المبلغ",
            "المجموع النهايي",
            "الاجمالي شامل",
            "المجموع شامل",
            "شامل الضريبه",
            "المبلغ المطلوب",
        )
    private val total = Phrases("total", "الاجمالي", "المجموع", "الصافي", "اجمالي", "المطلوب")
    private val tax = Phrases("vat", "tax", "gst", "الضريبه", "ضريبه", "ضريبه القيمه المضافه")
    private val taxTotal =
        Phrases(
            "total vat",
            "total tax",
            "vat total",
            "vat amount",
            "tax amount",
            "tax total",
            "اجمالي الضريبه",
            "مجموع الضريبه",
            "قيمه الضريبه",
        )

    /** "Tax" is in these too, but no amount follows. */
    private val taxButNoAmount =
        Phrases(
            "tax invoice",
            "vat invoice",
            "tax reg",
            "tax registration",
            "vat reg",
            "vat registration",
            "vat no",
            "vat number",
            "tax no",
            "tax number",
            "trn",
            "فاتوره ضريبيه",
            "الرقم الضريبي",
            "التسجيل الضريبي",
        )
    private val included = Phrases("incl", "inc", "including", "inclusive", "included", "includes", "شامل", "شامله", "تشمل")
    private val charge =
        Phrases(
            "service charge",
            "service fee",
            "tourism",
            "tourism dirham",
            "municipality",
            "municipality fee",
            "tip",
            "gratuity",
            "delivery",
            "delivery fee",
            "discount",
            "rounding",
            "round off",
            "خصم",
            "رسوم الخدمه",
            "رسوم التوصيل",
            "بقشيش",
        )
    private val cash = Phrases("cash", "cash tendered", "paid cash", "نقدا", "نقدي", "كاش")
    private val notCash =
        Phrases("cashier", "cash memo", "cash invoice", "cash receipt", "cash bill", "cash customer", "cashback")
    private val card =
        Phrases(
            "visa",
            "mastercard",
            "master card",
            "maestro",
            "amex",
            "american express",
            "credit card",
            "debit card",
            "card",
            "apple pay",
            "google pay",
            "samsung pay",
            "bank transfer",
            "contactless",
            "بطاقه",
            "بطاقه ايتمان",
            "فيزا",
            "ماستركارد",
            "تحويل بنكي",
        )
    private val tendered =
        Phrases("tendered", "tender", "amount paid", "paid", "received", "amount received", "المدفوع", "مدفوع", "المبلغ المدفوع")
    private val count =
        Phrases(
            "total items",
            "total qty",
            "total quantity",
            "total pcs",
            "total saved",
            "total savings",
            "total discount",
            "total points",
            "total km",
            "total distance",
            "items",
            "no of items",
            "points",
            "points balance",
            "loyalty",
            "saved",
            "you saved",
            "عدد الاصناف",
            "النقاط",
        )

    fun kindOf(row: Row): RowKind {
        fun has(phrases: Phrases) = finds(row, phrases)
        val isVat = has(taxTotal) || (has(tax) && !has(taxButNoAmount))
        return when {
            has(count) -> RowKind.COUNT
            has(balanceIsTotal) -> RowKind.TOTAL
            has(change) || has(balanceIsChange) -> RowKind.CHANGE
            has(net) -> RowKind.NET
            has(taxTotal) && !has(included) -> RowKind.VAT
            has(clearTotal) -> RowKind.TOTAL
            has(total) && !(isVat && !has(included)) -> RowKind.TOTAL
            isVat -> RowKind.VAT
            has(charge) -> RowKind.CHARGE
            paysCash(row) -> RowKind.TENDERED
            has(card) -> RowKind.CARD
            has(tendered) -> RowKind.TENDERED
            else -> RowKind.NONE
        }
    }

    fun isClearTotal(row: Row): Boolean = finds(row, clearTotal)

    fun paysCash(row: Row): Boolean = finds(row, cash) && !finds(row, notCash)

    fun paysByCard(row: Row): Boolean = finds(row, card)

    fun isTaxInvoice(row: Row): Boolean = finds(row, taxInvoice)

    fun saysTrn(row: Row): Boolean = finds(row, trn)

    fun hasNumberLabel(row: Row): Boolean = finds(row, number)

    /** The longest first: "invoice no" before "invoice". */
    val numberPhrases: List<List<String>> get() = numberInOrder

    fun saysDate(row: Row): Boolean = finds(row, date)

    fun saysOtherDate(row: Row): Boolean = finds(row, otherDate)

    fun saysCustomer(row: Row): Boolean = finds(row, customer)

    fun isTitle(row: Row): Boolean = finds(row, title)

    fun isContact(row: Row): Boolean = finds(row, contact)

    private val taxInvoice =
        Phrases("tax invoice", "taxinvoice", "vat invoice", "tax lnvoice", "فاتوره ضريبيه", "الفاتوره الضريبيه")
    private val trn =
        Phrases(
            "trn",
            "tax reg",
            "tax registration",
            "vat reg",
            "vat registration",
            "vat no",
            "vat number",
            "vat trn",
            "tax no",
            "tax number",
            "الرقم الضريبي",
            "التسجيل الضريبي",
            "رقم التسجيل الضريبي",
        )
    private val number =
        Phrases(
            "invoice no",
            "invoice number",
            "invoice",
            "invoice id",
            "inv no",
            "inv",
            "receipt no",
            "receipt number",
            "receipt",
            "bill no",
            "bill number",
            "bill",
            "check no",
            "check",
            "chk",
            "order no",
            "order",
            "order id",
            "booking",
            "folio",
            "folio no",
            "document no",
            "doc no",
            "transaction no",
            "trx",
            "trip id",
            "ref no",
            "reference",
            "ticket",
            "ticket no",
            "رقم الفاتوره",
            "رقم الايصال",
            "رقم الطلب",
            "فاتوره رقم",
            "ايصال رقم",
        )
    private val numberInOrder = number.all.sortedByDescending { it.size }
    private val date =
        Phrases(
            "date",
            "invoice date",
            "bill date",
            "dated",
            "issue date",
            "date of issue",
            "التاريخ",
            "تاريخ",
            "تاريخ الفاتوره",
            "تاريخ الاصدار",
        )
    private val otherDate =
        Phrases(
            "due",
            "due date",
            "expiry",
            "expires",
            "exp",
            "valid",
            "valid until",
            "arrival",
            "check in",
            "departure",
            "check out",
            "next",
            "renewal",
            "renews",
            "period",
            "delivery date",
            "return",
            "returns",
            "exchange",
            "till",
            "until",
            "الاستحقاق",
            "صالح",
            "الانتهاء",
        )
    private val customer =
        Phrases(
            "bill to",
            "billed to",
            "invoice to",
            "sold to",
            "customer",
            "customer name",
            "client",
            "guest",
            "guest name",
            "buyer",
            "ship to",
            "attention",
            "فاتوره الي",
            "العميل",
            "اسم العميل",
            "للعميل",
            "المشتري",
        )
    private val title =
        Phrases(
            "tax invoice",
            "simplified tax invoice",
            "simplified",
            "invoice",
            "receipt",
            "cash memo",
            "cash receipt",
            "cash bill",
            "original",
            "duplicate",
            "copy",
            "customer copy",
            "merchant copy",
            "welcome",
            "welcome to",
            "thank you",
            "فاتوره",
            "فاتوره ضريبيه",
            "فاتوره ضريبيه مبسطه",
            "ايصال",
            "ايصال دفع",
            "سند قبض",
            "اهلا وسهلا",
            "مرحبا",
            "شكرا",
        )
    private val contact =
        Phrases(
            "tel",
            "telephone",
            "phone",
            "ph",
            "mob",
            "mobile",
            "fax",
            "email",
            "e mail",
            "www",
            "http",
            "https",
            "p o box",
            "po box",
            "pobox",
            "street",
            "road",
            "rd",
            "st",
            "building",
            "bldg",
            "floor",
            "shop no",
            "hotline",
            "whatsapp",
            "هاتف",
            "تلفون",
            "جوال",
            "شارع",
            "بنايه",
            "مبني",
            "ص ب",
            "صندوق بريد",
        )

    private fun finds(
        row: Row,
        phrases: Phrases,
    ): Boolean =
        phrases.all.any { phrase ->
            position(row.english, phrase) >= 0 ||
                (row.hasArabic && position(row.arabic, phrase) >= 0)
        }

    /** Where the phrase begins in the words, or -1. */
    fun position(
        words: List<String>,
        phrase: List<String>,
    ): Int =
        (0..words.size - phrase.size).firstOrNull { start -> phrase.indices.all { isWord(words[start + it], phrase[it]) } } ?: -1

    /** "Charge" is one letter away from "change", but it is a word of its own and no misprint of the other. */
    private fun isWord(
        read: String,
        expected: String,
    ): Boolean = read == expected || (read !in vocabulary && Letters.alike(read, expected))
}
