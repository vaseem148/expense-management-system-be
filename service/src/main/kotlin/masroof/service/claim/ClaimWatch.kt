package masroof.service.claim

import kotlin.uuid.Uuid

/** Is told whenever a claim has taken a step, in the transaction of that step. In the demo the colleagues of a visitor learn here what waits for them. */
fun interface ClaimWatch {
    fun moved(
        worldId: Uuid,
        claimId: Uuid,
    )
}
