package io.github.nomadcxx.readify.net

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class EndpointVerdict { OK, NEEDS_LOCAL_PERMISSION, INSECURE, INVALID }

/** Decides which server addresses Readify may contact. Looks names up, so call it off the main thread. */
class EndpointPolicy(private val resolve: (String) -> List<InetAddress>) {
    class Lookup(val addresses: List<InetAddress>, val verdict: EndpointVerdict)

    fun check(url: String): EndpointVerdict {
        val parsed = url.toHttpUrlOrNull() ?: return EndpointVerdict.INVALID
        return lookUp(parsed.host, parsed.isHttps).verdict
    }

    /** Returns the addresses that were judged, so the caller can connect to exactly those. */
    fun lookUp(host: String, isHttps: Boolean): Lookup {
        val addresses = try {
            resolve(host)
        } catch (_: UnknownHostException) {
            emptyList()
        }
        // Android cannot look up these names until the app may use the local network.
        val isHiddenLocalName = addresses.isEmpty() && host.removeSuffix(".").endsWith(".local", ignoreCase = true)
        val verdict = if (isHiddenLocalName) {
            EndpointVerdict.NEEDS_LOCAL_PERMISSION
        } else {
            judge(addresses.map(::reachOf), isHttps)
        }
        return Lookup(addresses, verdict)
    }

    private fun judge(reaches: List<Reach>, isHttps: Boolean) = when {
        // Over HTTPS the certificate protects the request, so an unknown name can simply fail later.
        reaches.isEmpty() -> if (isHttps) EndpointVerdict.OK else EndpointVerdict.INVALID
        !isHttps && Reach.PUBLIC in reaches -> EndpointVerdict.INSECURE
        Reach.LOCAL in reaches -> EndpointVerdict.NEEDS_LOCAL_PERMISSION
        else -> EndpointVerdict.OK
    }

    private enum class Reach { LOOPBACK, LOCAL, PUBLIC }

    private fun reachOf(address: InetAddress): Reach {
        val bytes = unwrapIpv4(address.address)
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val isLocal = if (bytes.size == 4) {
            first == 10 ||
                (first == 172 && second in 16..31) ||
                (first == 192 && second == 168) ||
                (first == 169 && second == 254) || // link-local
                (first == 100 && second in 64..127) // Tailscale
        } else {
            first and 0xfe == 0xfc || // unique local, including Tailscale
                (first == 0xfe && second and 0xc0 == 0x80) // link-local
        }
        return when {
            isLocal -> Reach.LOCAL
            InetAddress.getByAddress(bytes).isLoopbackAddress -> Reach.LOOPBACK
            else -> Reach.PUBLIC
        }
    }

    /** `::ffff:a.b.c.d` reaches the IPv4 address `a.b.c.d`. */
    private fun unwrapIpv4(bytes: ByteArray): ByteArray {
        val isWrapped = bytes.size == 16 && (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
        return if (isWrapped) bytes.copyOfRange(12, 16) else bytes
    }
}

/** Before Android 17 every app may use the local network. After that, blocked connections just time out. */
fun isLocalNetworkGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
