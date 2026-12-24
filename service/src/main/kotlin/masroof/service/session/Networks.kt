package masroof.service.session

import java.net.Inet6Address
import java.net.InetAddress

/**
 * What counts as one address for the limits. A home with IPv6 gets a whole network of addresses (/64) and could take a new one for every attempt, so
 * the network counts and not the single address.
 */
internal fun networkOf(address: String): String {
    // Only what can be nothing but an IPv6 address is parsed: for a name, getByName would ask a name server.
    if (':' !in address) return address
    val parsed =
        runCatching { InetAddress.getByName(address.substringBefore('%')) }.getOrNull() as? Inet6Address ?: return address
    return parsed.address.take(BYTES_OF_NETWORK).joinToString("", postfix = "/64") { "%02x".format(it) }
}

private const val BYTES_OF_NETWORK = 8
