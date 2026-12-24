package masroof.service.db

import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.ForNoKeyUpdate
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/**
 * **The one order of locks.** Whoever changes something that belongs to a person (an expense or its receipt, a claim, a card payment and its
 * match, a repayment) locks this person first and is then alone with everything of theirs until the transaction ends. Several people are
 * locked at once, the smallest id first, so two batches that pay the same people wait for each other and never for ever. What is
 * shared by all, the counters of the numbers, comes last (see [Numbers]).
 *
 * `for no key update`, because the plain `for update` would also stop everybody who only mentions this person in a new row.
 */
fun JdbcTransaction.lockPeople(ids: Collection<Uuid>) {
    if (ids.isEmpty()) return
    PersonTable
        .select(PersonTable.id)
        .where { PersonTable.id inList ids.distinct() }
        .orderBy(PersonTable.id)
        .forUpdate(ForNoKeyUpdate())
        // Read to the end, not counted: the database refuses to lock rows that are only counted.
        .forEach { _ -> }
}
