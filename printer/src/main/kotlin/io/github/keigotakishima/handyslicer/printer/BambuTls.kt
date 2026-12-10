package io.github.keigotakishima.handyslicer.printer

import android.annotation.SuppressLint
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS for talking to a printer on the local network. The printer presents a certificate issued
 * for its serial number by Bambu's own CA, not for its IP address, so normal verification fails.
 * The user identifies the printer by IP address and access code, which is what authenticates
 * the connection; the certificate is not checked.
 */
internal object BambuTls {
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** One context for all connections, so the FTP data channel can resume the control channel's TLS session. */
    val context: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
    }

    val socketFactory: SSLSocketFactory get() = context.socketFactory
}
