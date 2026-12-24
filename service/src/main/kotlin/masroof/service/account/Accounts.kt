package masroof.service.account

import masroof.service.api.PasswordChange
import masroof.service.api.ProblemCode
import masroof.service.db.PersonTable
import masroof.service.db.Store
import masroof.service.http.Limits
import masroof.service.http.refuse
import masroof.service.session.Caller
import masroof.service.session.Sessions
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.minutes

/** What people do with their own account. */
class Accounts(
    private val store: Store,
    private val passwords: Passwords,
    private val limits: Limits,
    private val sessions: Sessions,
) {
    /** Whoever was signed in somewhere else has to know the new password: that is why people change it. */
    suspend fun changePassword(
        caller: Caller,
        wanted: PasswordChange,
    ) {
        // The people of the demo have no password, and a visitor must not give them one.
        if (caller.isVisitor) refuse(ProblemCode.demo_shared)
        limits.count("password ${caller.id}", most = 5, every = 15.minutes)
        val current =
            store.read {
                PersonTable
                    .select(
                        PersonTable.passwordHash,
                    ).where { PersonTable.id eq caller.id }
                    .single()[PersonTable.passwordHash]
            }
        if (current == null || !passwords.matches(wanted.current, current)) refuse(ProblemCode.wrong_credentials)
        val next = passwords.hash(wanted.next)
        store.write {
            val changed =
                PersonTable.update({ (PersonTable.id eq caller.id) and (PersonTable.passwordHash eq current) }) {
                    it[passwordHash] =
                        next
                }
            // Changed somewhere else while this one was computed: then "current" was not current any more.
            if (changed == 0) refuse(ProblemCode.wrong_credentials)
            sessions.endAll(caller.id, except = caller.sessionId)
        }
    }
}
