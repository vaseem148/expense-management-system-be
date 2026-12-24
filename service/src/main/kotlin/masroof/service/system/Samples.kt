package masroof.service.system

import masroof.core.LocalText
import masroof.service.api.Sample
import masroof.service.api.SampleId

/** The receipts for a visitor who has none at hand. Each shows something else; the texts say what. */
val samples: List<Sample> =
    listOf(
        sample(
            SampleId.karak,
            LocalText("Karak tea and a snack", "شاي كرك ووجبة خفيفة"),
            LocalText("A small receipt in two languages, everything is fine", "إيصال صغير بلغتين وكل شيء سليم"),
        ),
        sample(
            SampleId.client_lunch,
            LocalText("Lunch with clients", "غداء مع عملاء"),
            LocalText("Hospitality whose VAT the law does not give back", "ضيافة لا يسمح القانون باسترداد ضريبتها"),
        ),
        sample(
            SampleId.hotel,
            LocalText("Two nights in a hotel", "ليلتان في فندق"),
            LocalText("A price above the limit per night", "سعر يتجاوز الحد لليلة"),
        ),
        sample(
            SampleId.taxi,
            LocalText("Taxi", "سيارة أجرة"),
            LocalText("A receipt without VAT", "إيصال بلا ضريبة"),
        ),
        sample(
            SampleId.stationery_ar,
            LocalText("Stationery", "قرطاسية"),
            LocalText("A receipt that is only in Arabic", "إيصال بالعربية فقط"),
        ),
        sample(
            SampleId.cloud_usd,
            LocalText("Cloud hosting", "استضافة سحابية"),
            LocalText("A PDF invoice in dollars", "فاتورة PDF بالدولار"),
            mediaType = "application/pdf",
        ),
        sample(
            SampleId.wrong_vat,
            LocalText("Printer paper", "ورق طباعة"),
            LocalText("VAT that does not add up", "ضريبة لا يصح حسابها"),
        ),
        sample(
            SampleId.laptop_full,
            LocalText("A laptop", "حاسوب محمول"),
            LocalText("A full tax invoice for a large sum", "فاتورة ضريبية كاملة بمبلغ كبير"),
            mediaType = "application/pdf",
        ),
    )

private fun sample(
    id: SampleId,
    title: LocalText,
    shows: LocalText,
    mediaType: String = "image/jpeg",
) = Sample(id, title, shows, mediaType)
