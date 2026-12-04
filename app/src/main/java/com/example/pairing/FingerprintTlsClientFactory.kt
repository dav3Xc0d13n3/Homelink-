package com.example.pairing

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

class CertificatePinMismatchException(message: String) : CertificateException(message)

object FingerprintPinVerifier {

  fun parseSha256Bytes(rawPin: String): ByteArray? {
    val trimmed = rawPin.trim()
    if (trimmed.isEmpty()) return null

    if (trimmed.startsWith("sha256/", ignoreCase = true)) {
      val b64 = trimmed.substring(7).trim()
      val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return null
      return if (decoded.size == 32) decoded else null
    }

    val cleanedHex = trimmed
      .removePrefix("SHA256:")
      .removePrefix("sha256:")
      .replace(":", "")
      .replace("-", "")
      .replace(" ", "")

    if (cleanedHex.length == 64 && cleanedHex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
      return ByteArray(32) { index ->
        cleanedHex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
      }
    }
    return null
  }

  fun matchesLeafCertificate(cert: X509Certificate, expectedDigest: ByteArray): Boolean {
    val sha256 = MessageDigest.getInstance("SHA-256")
    val certDigest = sha256.digest(cert.encoded)
    if (MessageDigest.isEqual(certDigest, expectedDigest)) return true

    sha256.reset()
    val spkiDigest = sha256.digest(cert.publicKey.encoded)
    return MessageDigest.isEqual(spkiDigest, expectedDigest)
  }
}

object FingerprintTlsClientFactory {

  fun createClient(pinnedFingerprint: String?): OkHttpClient {
    val builder = OkHttpClient.Builder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(15, TimeUnit.SECONDS)
      .writeTimeout(10, TimeUnit.SECONDS)
      .followRedirects(false)
      .followSslRedirects(false)

    val expectedDigest = pinnedFingerprint
      ?.takeIf { it.isNotBlank() }
      ?.let {
        FingerprintPinVerifier.parseSha256Bytes(it)
          ?: throw CertificatePinMismatchException("Malformed SHA-256 pin format")
      }

    if (expectedDigest != null) {
      val pinnedTrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
          if (chain.isNullOrEmpty()) {
            throw CertificateException("Empty server certificate chain")
          }
          val leaf = chain[0]
          leaf.checkValidity()
          if (!FingerprintPinVerifier.matchesLeafCertificate(leaf, expectedDigest)) {
            throw CertificatePinMismatchException("Gateway certificate fingerprint does not match QR pin")
          }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
      }

      val sslContext = SSLContext.getInstance("TLS").apply {
        init(null, arrayOf<TrustManager>(pinnedTrustManager), SecureRandom())
      }

      // Gateway on LAN often uses IP or .local hostname bound to its self-signed cert;
      // cryptographic identity is enforced via the pinned leaf SHA-256 fingerprint above.
      val pinnedHostnameVerifier = HostnameVerifier { _, session ->
        val peerCert = runCatching { session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
        if (peerCert == null) {
          throw SSLPeerUnverifiedException("No peer X509 certificate present")
        }
        FingerprintPinVerifier.matchesLeafCertificate(peerCert, expectedDigest)
      }

      builder
        .sslSocketFactory(sslContext.socketFactory, pinnedTrustManager)
        .hostnameVerifier(pinnedHostnameVerifier)
    }

    return builder.build()
  }
}
