package masroof.service.db

import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.QueryBuilder

/** Which transactions this one can see, as text. When two are equal, nothing was written between them, by nobody. */
object CurrentSnapshot : Expression<String>() {
    override fun toQueryBuilder(queryBuilder: QueryBuilder) = queryBuilder { append("pg_current_snapshot()::text") }
}
