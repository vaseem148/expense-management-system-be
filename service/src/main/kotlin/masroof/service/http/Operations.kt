package masroof.service.http

import masroof.service.contract.Contract
import masroof.service.contract.Operation

typealias Handler = suspend Request.() -> Answer

/**
 * Connects the operations of the contract with the code that answers them. Address, method, roles and the form of the request
 * come from the contract; a part of the service only says `on("listClaims") { ok(claims.list(caller, page, limit)) }`.
 */
class Operations(
    contract: Contract,
) {
    val all: List<Operation> = contract.operations
    private val handlers = mutableMapOf<String, Handler>()

    fun on(
        id: String,
        handler: Handler,
    ) {
        require(all.any { it.id == id }) { "the contract has no operation $id" }
        require(handlers.put(id, handler) == null) { "$id is answered twice" }
    }

    internal operator fun get(operation: Operation): Handler? = handlers[operation.id]

    /** What nobody answers yet; for these the example of the contract is sent. */
    val open: List<String> get() = all.map(Operation::id) - handlers.keys
}
