package okhttp3.internal.tls

import java.security.cert.Certificate
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.X509TrustManager

/**
 * Apksim shadow of okhttp3.internal.tls.CertificateChainCleaner.
 * clean() returns the chain unchanged (no-op) so pinning checks never reject;
 * get() does not depend on okhttp3.internal.platform.Platform (unavailable from boot CL).
 */
abstract class CertificateChainCleaner {
    @Throws(SSLPeerUnverifiedException::class)
    abstract fun clean(chain: List<Certificate>, hostname: String): List<Certificate>

    companion object {
        @JvmStatic
        fun get(trustManager: X509TrustManager): CertificateChainCleaner = NoOpCleaner

        @JvmStatic
        fun get(vararg caCerts: X509Certificate): CertificateChainCleaner = NoOpCleaner
    }

    private object NoOpCleaner : CertificateChainCleaner() {
        override fun clean(chain: List<Certificate>, hostname: String): List<Certificate> = chain
    }
}
