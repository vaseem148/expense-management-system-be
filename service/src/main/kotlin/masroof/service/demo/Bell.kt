package masroof.service.demo

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import masroof.service.claim.ClaimWatch
import masroof.service.db.COMPANY_WORLD
import masroof.service.jobs.Jobs
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** Rings at the desks of the [Colleagues] when something waits for them, always inside of the transaction that is the reason. */
class Bell(
    private val jobs: Jobs,
    private val clock: Clock,
) : ClaimWatch {
    /** The company that everybody sees has a life of its own. */
    override fun moved(
        worldId: Uuid,
        claimId: Uuid,
    ) {
        if (worldId != COMPANY_WORLD) ring(CLAIM, claimId, after = 30.seconds)
    }

    fun payLater(worldId: Uuid) = ring(PAY, worldId, after = 45.seconds)

    fun paidLater(paymentId: Uuid) = ring(PAID, paymentId, after = 2.minutes)

    /** The next [scene] in the world of a visitor. */
    fun sceneLater(
        worldId: Uuid,
        scene: Int,
        after: Duration,
    ) = ring(SCENE, worldId, after, SCENE to JsonPrimitive(scene))

    private fun ring(
        kind: String,
        about: Uuid,
        after: Duration,
        vararg more: Pair<String, JsonPrimitive>,
    ) = jobs.add(
        kind,
        JsonObject(mapOf(ABOUT to JsonPrimitive(about.toString()), *more)),
        clock.now() + after,
        dedupeKey = "$kind $about",
    )

    companion object {
        const val CLAIM = "colleague-claim"
        const val PAY = "colleague-pay"
        const val PAID = "colleague-paid"
        const val SCENE = "visit-scene"
        private const val ABOUT = "about"

        fun about(payload: JsonObject): Uuid = Uuid.parse(payload.getValue(ABOUT).jsonPrimitive.content)

        fun scene(payload: JsonObject): Int = payload.getValue(SCENE).jsonPrimitive.int
    }
}
