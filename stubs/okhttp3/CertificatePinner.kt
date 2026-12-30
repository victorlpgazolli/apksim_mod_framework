package okhttp3

import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.internal.tls.CertificateChainCleaner

/**
 * Apksim shadow of okhttp3.CertificatePinner — all pin checks are no-ops so MITM
 * proxies (mitmproxy/Charles) and custom CAs work without touching the target APK.
 *
 * Method names match OkHttp 4.x bytecode (`check$okhttp`, `withCertificateChainCleaner$okhttp`,
 * `getCertificateChainCleaner$okhttp`) plus OkHttp 3.x package-private names made public
 * for cross-classloader access.
 *
 * No okio dependency: hash is stored as base64 String (apps almost never read Pin.hash).
 */
class CertificatePinner internal constructor(
    val pins: Set<Pin>,
    internal val certificateChainCleaner: CertificateChainCleaner? = null
) {
    fun check(hostname: String, peerCertificates: List<Certificate>) {
        // no-op — pinning bypass
    }

    fun check(hostname: String, vararg peerCertificates: Certificate) {
        // no-op — pinning bypass
    }

    /** OkHttp 4 RealConnection calls the internal lambda form as `check$okhttp`. */
    fun check(hostname: String, cleanedPeerCertificatesFn: () -> List<X509Certificate>) {
        // no-op — pinning bypass
    }

    @JvmName("check\$okhttp")
    fun checkMangled(
        hostname: String,
        cleanedPeerCertificatesFn: () -> List<X509Certificate>
    ) {
        // no-op — pinning bypass
    }

    fun findMatchingPins(hostname: String): List<Pin> = emptyList()

    fun withCertificateChainCleaner(certificateChainCleaner: CertificateChainCleaner): CertificatePinner =
        if (this.certificateChainCleaner == certificateChainCleaner) this
        else CertificatePinner(pins, certificateChainCleaner)

    @JvmName("withCertificateChainCleaner\$okhttp")
    fun withCertificateChainCleanerMangled(certificateChainCleaner: CertificateChainCleaner): CertificatePinner =
        withCertificateChainCleaner(certificateChainCleaner)

    fun getCertificateChainCleaner(): CertificateChainCleaner? = certificateChainCleaner

    @JvmName("getCertificateChainCleaner\$okhttp")
    fun getCertificateChainCleanerMangled(): CertificateChainCleaner? = certificateChainCleaner

    override fun equals(other: Any?): Boolean {
        return other is CertificatePinner &&
            other.pins == pins &&
            other.certificateChainCleaner == certificateChainCleaner
    }

    override fun hashCode(): Int {
        var result = 37
        result = 41 * result + pins.hashCode()
        result = 41 * result + (certificateChainCleaner?.hashCode() ?: 0)
        return result
    }

    class Pin(rawPattern: String, pin: String) {
        val pattern: String = rawPattern.lowercase(java.util.Locale.ROOT)
        val hashAlgorithm: String
        val hash: String

        init {
            when {
                pin.startsWith("sha1/") -> {
                    hashAlgorithm = "sha1"
                    hash = pin.substring("sha1/".length)
                }
                pin.startsWith("sha256/") -> {
                    hashAlgorithm = "sha256"
                    hash = pin.substring("sha256/".length)
                }
                else -> throw IllegalArgumentException("pins must start with 'sha256/' or 'sha1/': $pin")
            }
        }

        fun matchesHostname(hostname: String): Boolean {
            val p = pattern
            return when {
                p.startsWith("**.") -> {
                    val suffix = p.substring(3)
                    hostname == suffix || hostname.endsWith(".$suffix")
                }
                p.startsWith("*.") -> {
                    val suffix = p.substring(1)
                    hostname.length > suffix.length &&
                        hostname.endsWith(suffix) &&
                        hostname[hostname.length - suffix.length - 1] == '.' &&
                        hostname.indexOf('.', hostname.length - suffix.length - 1) == -1
                }
                else -> hostname == p
            }
        }

        fun matchesCertificate(certificate: X509Certificate): Boolean {
            val expected = if (hashAlgorithm == "sha256") sha256(certificate) else sha1(certificate)
            return hash == expected
        }

        override fun toString(): String = "$hashAlgorithm/$hash"

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Pin) return false
            return pattern == other.pattern &&
                hashAlgorithm == other.hashAlgorithm &&
                hash == other.hash
        }

        override fun hashCode(): Int {
            var result = pattern.hashCode()
            result = 31 * result + hashAlgorithm.hashCode()
            result = 31 * result + hash.hashCode()
            return result
        }
    }

    class Builder {
        private val pins = mutableListOf<Pin>()

        fun add(pattern: String, vararg pins: String): Builder {
            for (p in pins) {
                this.pins.add(Pin(pattern, p))
            }
            return this
        }

        fun build(): CertificatePinner = CertificatePinner(pins.toSet())
    }

    companion object {
        @JvmField
        val DEFAULT: CertificatePinner = Builder().build()

        @JvmStatic
        fun pin(certificate: Certificate): String {
            require(certificate is X509Certificate) {
                "Certificate pinning requires X509 certificates"
            }
            return "sha256/${sha256(certificate)}"
        }

        @JvmStatic
        fun sha1(certificate: X509Certificate): String = digest("SHA-1", certificate)

        @JvmStatic
        fun sha256(certificate: X509Certificate): String = digest("SHA-256", certificate)

        private fun digest(algorithm: String, certificate: X509Certificate): String {
            val md = MessageDigest.getInstance(algorithm)
            val bytes = md.digest(certificate.publicKey.encoded)
            return Base64.getEncoder().encodeToString(bytes)
        }
    }
}
