package masroof.core.demo

import masroof.core.LocalText
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.core.money.Money
import java.math.BigInteger
import kotlin.uuid.Uuid

/** The departments of the reference data. */
internal enum class Team(
    val number: Int,
) {
    strategy(201),
    technology(202),
    operations(203),
    business(204),
    people(205),
    finance(206),
    ;

    val id: Uuid = fixedId(number)
}

/** The ids of the reference data and of the people of the company are the same everywhere. */
internal fun fixedId(number: Int): Uuid = Uuid.parse("01a2a7ec-2200-7000-8000-" + number.toString().padStart(12, '0'))

/** Somebody who works for the company, and how much this person is on the road: how often in a month. */
internal class Member(
    val number: Int,
    val name: LocalText,
    val jobTitle: LocalText,
    val team: Team,
    val grade: Grade,
    val role: Role,
    val manager: Int?,
    val card: Card? = null,
    val id: Uuid = fixedId(number),
    val managerId: Uuid? = manager?.let(::fixedId),
    val cardId: Uuid = fixedId(1_000 + number),
) {
    class Card(
        val label: String,
        val last4: String,
        val limit: Long,
    )

    val email: String =
        name.en
            .lowercase()
            .replace(" al ", " al-")
            .replace(' ', '.') + "@seventhdune.example"
    val iban: String = ibanOf(7_140_000_000L + number * 7_919L)
}

/** An account number that is made up, but whose check digits are right: AE, two check digits, three for a bank that does not exist, sixteen more. */
internal fun ibanOf(number: Long): String {
    val account = "990" + number.toString().padStart(16, '0')
    // ISO 13616: letters are numbers from 10 on, and the whole has to leave 1 when it is divided by 97.
    val rest = BigInteger(account + "101400").mod(BigInteger.valueOf(97)).toInt()
    return "AE" + (98 - rest).toString().padStart(2, '0') + account
}

/** The forty people of Seventh Dune Consulting. All are made up. */
internal object Cast {
    private fun member(
        number: Int,
        name: String,
        nameAr: String,
        title: String,
        titleAr: String,
        team: Team,
        grade: Grade,
        manager: Int?,
        role: Role = Role.employee,
        card: Member.Card? = null,
    ) = Member(number, LocalText(name, nameAr), LocalText(title, titleAr), team, grade, role, manager, card)

    private fun card(
        label: String,
        last4: String,
        dirhams: Long,
    ) = Member.Card(label, last4, Money.aed(dirhams * 100).amount)

    val members: List<Member> =
        listOf(
            member(
                107,
                "Khalid Al Marri",
                "خالد المري",
                "Managing Partner",
                "الشريك المدير",
                Team.strategy,
                Grade.partner,
                null,
                Role.manager,
                card("Managing partner", "1096", 60_000),
            ),
            member(
                101,
                "Layla Mansour",
                "ليلى منصور",
                "Head of Strategy",
                "رئيسة قسم الاستراتيجية",
                Team.strategy,
                Grade.principal,
                107,
                Role.manager,
                card("Strategy travel", "4417", 40_000),
            ),
            member(
                102,
                "Priya Nair",
                "بريا ناير",
                "Consultant",
                "مستشارة",
                Team.strategy,
                Grade.consultant,
                101,
                card = card("Strategy travel", "4423", 25_000),
            ),
            member(108, "Mei Lin Tan", "مي لين تان", "Analyst", "محللة", Team.strategy, Grade.associate, 101),
            member(109, "Sara Haddad", "سارة حداد", "Consultant", "مستشارة", Team.strategy, Grade.consultant, 101),
            member(
                110,
                "Marcus Weber",
                "ماركوس فيبر",
                "Senior Consultant",
                "مستشار أول",
                Team.strategy,
                Grade.consultant,
                101,
                card = card("Strategy travel", "4431", 25_000),
            ),
            member(
                111,
                "Noura Al Ketbi",
                "نورة الكتبي",
                "Principal Consultant",
                "مستشارة رئيسية",
                Team.strategy,
                Grade.principal,
                101,
                card = card("Strategy travel", "4438", 35_000),
            ),
            member(112, "James Whitfield", "جيمس ويتفيلد", "Consultant", "مستشار", Team.strategy, Grade.consultant, 101),
            member(113, "Ananya Iyer", "أنانيا آير", "Analyst", "محللة", Team.strategy, Grade.associate, 101),
            member(
                103,
                "Daniel Okafor",
                "دانيال أوكافور",
                "Head of Technology",
                "رئيس قسم التقنية",
                Team.technology,
                Grade.principal,
                107,
                Role.manager,
                card("Technology tools", "8032", 40_000),
            ),
            member(
                114,
                "Arjun Menon",
                "أرجون مينون",
                "Software Architect",
                "مهندس معماري للبرمجيات",
                Team.technology,
                Grade.consultant,
                103,
                card = card("Technology tools", "8047", 20_000),
            ),
            member(
                115,
                "Elena Petrova",
                "إيلينا بتروفا",
                "Data Engineer",
                "مهندسة بيانات",
                Team.technology,
                Grade.consultant,
                103,
            ),
            member(
                116,
                "Omar Siddiqui",
                "عمر صديقي",
                "Cloud Engineer",
                "مهندس سحابي",
                Team.technology,
                Grade.consultant,
                103,
                card = card("Cloud services", "8055", 20_000),
            ),
            member(
                117,
                "Grace Mwangi",
                "غريس موانغي",
                "Product Designer",
                "مصممة منتجات",
                Team.technology,
                Grade.consultant,
                103,
            ),
            member(118, "Tomas Novak", "توماس نوفاك", "Data Analyst", "محلل بيانات", Team.technology, Grade.associate, 103),
            member(
                119,
                "Reem Al Hosani",
                "ريم الحوسني",
                "Software Engineer",
                "مهندسة برمجيات",
                Team.technology,
                Grade.associate,
                103,
            ),
            member(
                120,
                "Kenji Watanabe",
                "كينجي واتانابي",
                "Security Consultant",
                "مستشار أمن معلومات",
                Team.technology,
                Grade.consultant,
                103,
            ),
            member(121, "Aisha Bello", "عائشة بيلو", "Quality Engineer", "مهندسة جودة", Team.technology, Grade.associate, 103),
            member(
                122,
                "Carlos Mendes",
                "كارلوس مينديز",
                "Head of Operations",
                "رئيس قسم العمليات",
                Team.operations,
                Grade.principal,
                107,
                Role.manager,
                card("Operations", "2610", 30_000),
            ),
            member(
                123,
                "Maryam Yusuf",
                "مريم يوسف",
                "Operations Lead",
                "قائدة العمليات",
                Team.operations,
                Grade.consultant,
                122,
                card = card("Operations", "2618", 20_000),
            ),
            member(
                124,
                "Ravi Kulkarni",
                "رافي كولكارني",
                "Facilities Coordinator",
                "منسق المرافق",
                Team.operations,
                Grade.associate,
                122,
            ),
            member(125, "Joy Santos", "جوي سانتوس", "Office Coordinator", "منسقة المكتب", Team.operations, Grade.associate, 122),
            member(
                126,
                "Hamad Al Falasi",
                "حمد الفلاسي",
                "Project Operations",
                "عمليات المشاريع",
                Team.operations,
                Grade.consultant,
                122,
            ),
            member(
                127,
                "Linh Tran",
                "لين تران",
                "Logistics Coordinator",
                "منسقة الخدمات اللوجستية",
                Team.operations,
                Grade.associate,
                122,
            ),
            member(
                128,
                "Nadia Rahimi",
                "نادية رحيمي",
                "Head of Business Development",
                "رئيسة قسم تطوير الأعمال",
                Team.business,
                Grade.partner,
                107,
                Role.manager,
                card("Clients", "7702", 50_000),
            ),
            member(
                129,
                "Thomas Keller",
                "توماس كيلر",
                "Business Development Manager",
                "مدير تطوير الأعمال",
                Team.business,
                Grade.principal,
                128,
                card = card("Clients", "7719", 35_000),
            ),
            member(
                130,
                "Yara Khoury",
                "يارا خوري",
                "Key Account Manager",
                "مديرة حسابات رئيسية",
                Team.business,
                Grade.consultant,
                128,
                card = card("Clients", "7725", 25_000),
            ),
            member(
                131,
                "Sanjay Pillai",
                "سانجاي بيلاي",
                "Business Development Manager",
                "مدير تطوير الأعمال",
                Team.business,
                Grade.consultant,
                128,
                card = card("Clients", "7733", 25_000),
            ),
            member(
                132,
                "Chloe Martin",
                "كلوي مارتن",
                "Partnerships Manager",
                "مديرة الشراكات",
                Team.business,
                Grade.consultant,
                128,
            ),
            member(
                133,
                "Faisal Al Harbi",
                "فيصل الحربي",
                "Regional Lead",
                "قائد إقليمي",
                Team.business,
                Grade.principal,
                128,
                card = card("Clients", "7741", 35_000),
            ),
            member(134, "Zainab Qureshi", "زينب قريشي", "Bid Coordinator", "منسقة العطاءات", Team.business, Grade.associate, 128),
            member(
                106,
                "Hana Kim",
                "هانا كيم",
                "Head of People and Office",
                "رئيسة الموارد البشرية والمكتب",
                Team.people,
                Grade.principal,
                107,
                Role.manager,
                card("People and office", "5524", 30_000),
            ),
            member(
                135,
                "Lucas Andrade",
                "لوكاس أندرادي",
                "People Partner",
                "شريك الموارد البشرية",
                Team.people,
                Grade.consultant,
                106,
            ),
            member(136, "Salma Idris", "سلمى إدريس", "Recruiter", "أخصائية توظيف", Team.people, Grade.associate, 106),
            member(
                137,
                "Peter Osei",
                "بيتر أوسي",
                "Office Manager",
                "مدير المكتب",
                Team.people,
                Grade.associate,
                106,
                card = card("People and office", "5530", 20_000),
            ),
            member(
                104,
                "Fatima Al Suwaidi",
                "فاطمة السويدي",
                "Finance Director",
                "المديرة المالية",
                Team.finance,
                Grade.principal,
                107,
                Role.finance,
                card("Finance", "3301", 30_000),
            ),
            member(105, "Yusuf Rahman", "يوسف رحمن", "Accountant", "محاسب", Team.finance, Grade.consultant, 104, Role.finance),
            member(
                138,
                "Isabel Romero",
                "إيزابيل روميرو",
                "Financial Controller",
                "مراقبة مالية",
                Team.finance,
                Grade.consultant,
                104,
                Role.finance,
            ),
            member(139, "Vikram Desai", "فيكرام ديساي", "Payroll Specialist", "أخصائي رواتب", Team.finance, Grade.associate, 104),
            member(
                140,
                "Huda Al Zaabi",
                "هدى الزعابي",
                "Systems Administrator",
                "مسؤولة الأنظمة",
                Team.finance,
                Grade.consultant,
                104,
                Role.admin,
            ),
        )

    val byNumber: Map<Int, Member> = members.associateBy(Member::number)
}
