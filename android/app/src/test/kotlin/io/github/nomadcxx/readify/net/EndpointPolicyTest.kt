package io.github.nomadcxx.readify.net

import io.github.nomadcxx.readify.net.EndpointVerdict.INSECURE
import io.github.nomadcxx.readify.net.EndpointVerdict.INVALID
import io.github.nomadcxx.readify.net.EndpointVerdict.NEEDS_LOCAL_PERMISSION
import io.github.nomadcxx.readify.net.EndpointVerdict.OK
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Test

class EndpointPolicyTest {
    private val names = mapOf(
        "api.openai.com" to listOf("162.159.140.245"),
        "example.com" to listOf("93.184.215.14"),
        "localhost" to listOf("127.0.0.1", "::1"),
        "home.example" to listOf("192.168.1.5"),
        "phone.local" to listOf("127.0.0.1"),
        "nas.local" to listOf("192.168.1.5"),
        "public.local" to listOf("93.184.215.14"),
        "mixed.example" to listOf("192.168.1.5", "93.184.215.14"),
        "phone-and-home.example" to listOf("127.0.0.1", "192.168.1.5"),
    )

    private val policy = EndpointPolicy { host ->
        val addresses = names[host]
            ?: if (host.first().isDigit() || ':' in host) listOf(host) else throw UnknownHostException(host)
        addresses.map(InetAddress::getByName)
    }

    private fun assertVerdict(expected: EndpointVerdict, vararg urls: String) {
        for (url in urls) assertEquals(url, expected, policy.check(url))
    }

    @Test
    fun `public addresses need https`() {
        assertVerdict(OK, "https://api.openai.com/v1", "https://93.184.215.14/v1")
        assertVerdict(INSECURE, "http://example.com/v1", "http://93.184.215.14/v1", "http://[2606:4700::1111]/v1")
    }

    @Test
    fun `the phone itself never needs permission`() {
        assertVerdict(
            OK,
            "http://127.0.0.1:8004/v1",
            "http://127.8.9.10/v1",
            "http://localhost:8004/v1",
            "https://localhost/v1",
            "http://[::1]:8004/v1",
        )
    }

    @Test
    fun `private addresses need local network permission over http and https`() {
        assertVerdict(
            NEEDS_LOCAL_PERMISSION,
            "http://192.168.1.5:8004/v1",
            "http://10.0.0.2/v1",
            "http://172.16.0.1/v1",
            "http://172.31.255.254/v1",
            "http://169.254.10.1/v1",
            "https://192.168.1.5/v1",
            "http://home.example/v1",
            "https://home.example/v1",
        )
        assertVerdict(
            INSECURE,
            "http://172.15.0.1/v1",
            "http://172.32.0.1/v1",
            "http://192.169.0.1/v1",
            "http://169.253.0.1/v1",
            "http://11.0.0.1/v1",
        )
    }

    @Test
    fun `tailscale addresses count as local`() {
        assertVerdict(
            NEEDS_LOCAL_PERMISSION,
            "http://100.64.0.1/v1",
            "http://100.127.255.254/v1",
            "http://[fd7a:115c:a1e0::1]/v1",
        )
        assertVerdict(INSECURE, "http://100.128.0.1/v1", "http://100.63.255.254/v1")
    }

    @Test
    fun `local IPv6 ranges count as local`() {
        assertVerdict(NEEDS_LOCAL_PERMISSION, "http://[fc00::1]/v1", "http://[fe80::1]/v1", "http://[febf::1]/v1")
        assertVerdict(INSECURE, "http://[fec0::1]/v1", "http://[fe00::1]/v1")
    }

    @Test
    fun `IPv4 addresses written as IPv6 follow the IPv4 rules`() {
        assertVerdict(OK, "http://[::ffff:127.0.0.1]/v1")
        assertVerdict(NEEDS_LOCAL_PERMISSION, "http://[::ffff:192.168.1.5]/v1")
        assertVerdict(INSECURE, "http://[::ffff:93.184.215.14]/v1")

        // A resolver can also return one that Java has not unwrapped.
        val bytes = ByteArray(16).apply {
            this[10] = -1
            this[11] = -1
            this[12] = 192.toByte()
            this[13] = 168.toByte()
            this[15] = 1
        }
        val wrapped = EndpointPolicy { listOf(Inet6Address.getByAddress(null, bytes, 0)) }
        assertEquals(NEEDS_LOCAL_PERMISSION, wrapped.check("http://home.example"))
    }

    @Test
    fun `every address of a name counts`() {
        assertVerdict(INSECURE, "http://mixed.example/v1")
        assertVerdict(NEEDS_LOCAL_PERMISSION, "https://mixed.example/v1", "http://phone-and-home.example/v1")
    }

    @Test
    fun `an unknown name is invalid over http only`() {
        assertVerdict(INVALID, "http://missing.example/v1")
        assertVerdict(OK, "https://missing.example/v1")
    }

    @Test
    fun `an unknown local name needs permission before it can be looked up`() {
        assertVerdict(
            NEEDS_LOCAL_PERMISSION,
            "http://server.local:8004/v1",
            "https://server.local/v1",
            "http://Server.LOCAL/v1",
            "http://server.local./v1",
        )
        assertVerdict(INVALID, "http://serverlocal/v1", "http://server.local.example/v1")
    }

    @Test
    fun `a local name that resolves follows its addresses`() {
        assertVerdict(OK, "http://phone.local/v1", "https://public.local/v1")
        assertVerdict(NEEDS_LOCAL_PERMISSION, "http://nas.local/v1")
        assertVerdict(INSECURE, "http://public.local/v1")
    }

    @Test
    fun `other schemes and malformed addresses are invalid`() {
        assertVerdict(INVALID, "ftp://x", "", "   ", "http://", "192.168.1.5:8004", "file:///etc/hosts")
    }
}
