package masroof.core.money

import masroof.core.LocalText

/** The currencies that Masroof knows, with the number of decimals of ISO 4217: a dinar has 1000 fils, a yen has nothing smaller. */
enum class Currency(
    val decimals: Int,
    val label: LocalText,
) {
    AED(2, LocalText("UAE dirham", "درهم إماراتي")),
    USD(2, LocalText("US dollar", "دولار أمريكي")),
    EUR(2, LocalText("Euro", "يورو")),
    GBP(2, LocalText("Pound sterling", "جنيه إسترليني")),
    SAR(2, LocalText("Saudi riyal", "ريال سعودي")),
    QAR(2, LocalText("Qatari riyal", "ريال قطري")),
    KWD(3, LocalText("Kuwaiti dinar", "دينار كويتي")),
    BHD(3, LocalText("Bahraini dinar", "دينار بحريني")),
    OMR(3, LocalText("Omani rial", "ريال عماني")),
    INR(2, LocalText("Indian rupee", "روبية هندية")),
    CHF(2, LocalText("Swiss franc", "فرنك سويسري")),
    SGD(2, LocalText("Singapore dollar", "دولار سنغافوري")),
    JPY(0, LocalText("Japanese yen", "ين ياباني")),
    ;

    /** How many of the smallest unit make one whole: 100 for a dirham, 1000 for a dinar, 1 for a yen. */
    val perUnit: Long = generateSequence(1L) { it * 10 }.elementAt(decimals)

    companion object {
        /** Null for a code that Masroof does not know. */
        fun of(code: String): Currency? = entries.firstOrNull { it.name == code }
    }
}
