package com.example.pairing

import com.example.BuildConfig
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

interface PairingRepository {
  suspend fun pairWithGateway(attempt: PairingAttempt): PairingResult
}

class RealPairingRepository : PairingRepository {

  override suspend fun pairWithGateway(attempt: PairingAttempt): PairingResult = withContext(Dispatchers.IO) {
    val cleanUrl = attempt.gatewayUrl.trim().trimEnd('/')
    if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
      return@withContext PairingResult.Failure(
        PairingError.InvalidPairing("Gateway URL must use HTTPS."),
      )
    }

    val baseHttpUrl = cleanUrl.toHttpUrlOrNull()
      ?: return@withContext PairingResult.Failure(
        PairingError.InvalidPairing("Invalid gateway URL format."),
      )

    val pairUrl = baseHttpUrl.newBuilder()
      .addPathSegment("pair")
      .build()

    val client = try {
      FingerprintTlsClientFactory.createClient(attempt.gatewayFingerprint)
    } catch (_: CertificatePinMismatchException) {
      return@withContext PairingResult.Failure(PairingError.CertificateMismatch)
    }

    val bodyJson = JSONObject().apply {
      put("token", attempt.token.trim())
      put("device_id", attempt.deviceId)
      put("device_name", attempt.deviceName)
      put("public_key", attempt.devicePublicKey)
    }

    val request = Request.Builder()
      .url(pairUrl)
      .post(bodyJson.toString().toRequestBody(JSON_MEDIA_TYPE))
      .header("Accept", "application/json")
      .build()

    try {
      client.newCall(request).execute().use { response ->
        val responseBody = response.body?.string().orEmpty()
        when {
          response.code == 401 || response.code == 410 -> {
            PairingResult.Failure(PairingError.ExpiredOrUsedCode)
          }
          response.code == 400 || response.code == 422 -> {
            val lower = responseBody.lowercase()
            if (lower.contains("expired") || lower.contains("used")) {
              PairingResult.Failure(PairingError.ExpiredOrUsedCode)
            } else {
              PairingResult.Failure(
                PairingError.InvalidPairing("Gateway rejected pairing request (HTTP ${response.code})."),
              )
            }
          }
          !response.isSuccessful -> {
            PairingResult.Failure(
              PairingError.InvalidPairing("Unexpected gateway response (HTTP ${response.code})."),
            )
          }
          else -> parseSuccessResponse(
            rawBody = responseBody,
            gatewayUrl = cleanUrl,
            fingerprint = attempt.gatewayFingerprint.orEmpty(),
          )
        }
      }
    } catch (e: CertificatePinMismatchException) {
      PairingResult.Failure(PairingError.CertificateMismatch)
    } catch (e: SSLPeerUnverifiedException) {
      PairingResult.Failure(PairingError.CertificateMismatch)
    } catch (e: SSLHandshakeException) {
      if (hasPinMismatchCause(e)) {
        PairingResult.Failure(PairingError.CertificateMismatch)
      } else {
        PairingResult.Failure(PairingError.CertificateMismatch)
      }
    } catch (e: SSLException) {
      PairingResult.Failure(PairingError.CertificateMismatch)
    } catch (_: SocketTimeoutException) {
      PairingResult.Failure(PairingError.GatewayUnreachable(cleanUrl))
    } catch (_: ConnectException) {
      PairingResult.Failure(PairingError.GatewayUnreachable(cleanUrl))
    } catch (_: UnknownHostException) {
      PairingResult.Failure(PairingError.GatewayUnreachable(cleanUrl))
    } catch (_: IOException) {
      PairingResult.Failure(PairingError.GatewayUnreachable(cleanUrl))
    }
  }

  private fun parseSuccessResponse(
    rawBody: String,
    gatewayUrl: String,
    fingerprint: String,
  ): PairingResult {
    val json = runCatching { JSONObject(rawBody) }.getOrNull()
      ?: return PairingResult.Failure(PairingError.InvalidPairing("Gateway returned invalid JSON."))

    val gatewayPublicKey = json.optString("gateway_public_key").trim()
    val endpoint = json.optString("endpoint").trim()
    val tunnelIp = json.optString("tunnel_ip").trim()

    if (gatewayPublicKey.isEmpty() || endpoint.isEmpty() || tunnelIp.isEmpty()) {
      return PairingResult.Failure(
        PairingError.InvalidPairing("Gateway response is missing required WireGuard fields."),
      )
    }

    val dnsList = parseDnsServers(json.opt("dns"))
    val gatewayName = json.optString("gateway_name").trim().ifBlank { "Home Gateway" }
    val sessionExpiry = json.optString("session_expires_at").trim().ifBlank {
      Instant.now().plus(30, ChronoUnit.DAYS).toString()
    }

    val isRelay = json.optBoolean("is_relay", false)
    val relayLinkPort = json.optInt("relay_link_port", 0).takeIf { it > 0 }

    return PairingResult.Success(
      PairedGatewayConfig(
        gatewayName = gatewayName,
        gatewayUrl = gatewayUrl,
        gatewayPublicKey = gatewayPublicKey,
        gatewayFingerprint = fingerprint,
        endpoint = endpoint,
        tunnelIp = tunnelIp,
        dnsServers = dnsList,
        sessionExpiresAtIso = sessionExpiry,
        pairedAtEpochMillis = System.currentTimeMillis(),
        isRelayEndpoint = isRelay,
        relayLinkPort = relayLinkPort,
      ),
    )
  }

  private fun parseDnsServers(rawDns: Any?): List<String> {
    return when (rawDns) {
      is JSONArray -> buildList {
        for (i in 0 until rawDns.length()) {
          val value = rawDns.optString(i).trim()
          if (value.isNotEmpty()) add(value)
        }
      }
      is String -> rawDns.split(",").map { it.trim() }.filter { it.isNotEmpty() }
      else -> emptyList()
    }
  }

  private fun hasPinMismatchCause(throwable: Throwable?): Boolean {
    var current = throwable
    while (current != null) {
      if (current is CertificatePinMismatchException) return true
      current = current.cause
    }
    return false
  }

  private companion object {
    val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
  }
}

/**
 * Debug-only simulated gateway for testing pairing flows without a physical home gateway.
 * Guarded by BuildConfig.DEBUG and never active in release builds.
 */
class DebugFakeGateway : PairingRepository {

  override suspend fun pairWithGateway(attempt: PairingAttempt): PairingResult {
    if (!BuildConfig.DEBUG) {
      return PairingResult.Failure(
        PairingError.InvalidPairing("DebugFakeGateway is disabled in release builds."),
      )
    }

    delay(750L)

    return when (attempt.token.trim()) {
      "000000" -> PairingResult.Failure(PairingError.ExpiredOrUsedCode)
      "999999" -> PairingResult.Failure(PairingError.CertificateMismatch)
      "111111" -> PairingResult.Failure(PairingError.GatewayUnreachable(attempt.gatewayUrl))
      "222222" -> PairingResult.Failure(PairingError.InvalidPairing("Simulated invalid pairing payload."))
      else -> PairingResult.Success(
        PairedGatewayConfig(
          gatewayName = "Debug-Fake-Pi4 (Simulated)",
          gatewayUrl = attempt.gatewayUrl.ifBlank { "https://192.168.1.50:8443" },
          gatewayPublicKey = "gwDebug7kL9xQ2mVp4Rt8Na1Bc3De5Fg6Hi7Jk8Lm0=",
          gatewayFingerprint = attempt.gatewayFingerprint ?: "sha256/47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
          endpoint = "home-debug.example.net:51820",
          tunnelIp = "10.8.0.2/32",
          dnsServers = listOf("10.8.0.1", "1.1.1.1"),
          sessionExpiresAtIso = Instant.now().plus(30, ChronoUnit.DAYS).toString(),
          pairedAtEpochMillis = System.currentTimeMillis(),
        ),
      )
    }
  }
}

object PairingRepositoryProvider {
  private val realRepository by lazy { RealPairingRepository() }
  private val debugFakeGateway by lazy { DebugFakeGateway() }

  fun get(useDebugFakeGateway: Boolean): PairingRepository {
    return if (BuildConfig.DEBUG && useDebugFakeGateway) {
      debugFakeGateway
    } else {
      realRepository
    }
  }
}
