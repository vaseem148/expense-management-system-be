package masroof.core.demo

import masroof.core.expense.CategoryCode
import masroof.core.rule.FindingCode

/** What the colleagues of a visitor write while the visitor is there. */
object Replies {
    /** The one question that a manager asks about a warning before the claim goes through. */
    fun question(
        code: FindingCode,
        category: CategoryCode?,
    ): String =
        when (code) {
            FindingCode.over_limit -> {
                when (category) {
                    CategoryCode.hotel -> "Was there no cheaper room near the client? One sentence is enough."
                    CategoryCode.client_meal -> "Did the client choose the place? One sentence is enough."
                    else -> "Why did this cost more than the limit? One sentence is enough."
                }
            }

            FindingCode.receipt_missing -> {
                "One line has no receipt. Do you still have it?"
            }

            FindingCode.category_blocked -> {
                "We do not usually pay this. What was it for?"
            }

            FindingCode.closed_day -> {
                "This was on a day off. Which work was it for?"
            }

            FindingCode.too_old -> {
                "Why does this come so late? One sentence is enough."
            }

            FindingCode.duplicate_receipt -> {
                "Two lines look like the same purchase. Were there really two?"
            }

            FindingCode.paid_by_card -> {
                "Was this not paid with the company card?"
            }

            FindingCode.split_purchase -> {
                "Was this one purchase in two parts? One sentence is enough."
            }

            FindingCode.unusual_amount -> {
                "This is more than usual. Is the amount right?"
            }

            FindingCode.incomplete -> {
                "Something is missing in one line. Please look at it again."
            }
        }

    /** When the rules have stopped the claim after it was handed in. */
    const val STOPPED = "The rules stop one line now. Please look at the one that is marked."

    /** When a colleague hands in something about which the rules have a warning. */
    const val REASON = "Agreed with the head of the project before."

    /** The answer to a question that the visitor has asked: it has to fit to all of them. */
    const val ANSWER = "Thank you for asking. I have checked it against the receipt, it is right as it stands."
}
