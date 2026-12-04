package com.example.pairing

import java.time.Instant
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

object QrPayloadParser {

  fun parse(rawJson: String, nowEpochMillis: Long = System.currentTimeMillis()): Result<QrPairingPayload> {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) {
      return Result.failure(PairingValidationException(PairingError.InvalidPairing("QR code is empty.")))
    }

    val json = runCatching { JSONObject(trimmed) }.getOrNull()
      ?: return Result.failure(PairingValidationException(PairingError.InvalidPairing("QR code does not contain valid JSON.")))

    val gatewayUrl = json.optString("gateway_url").trim().trimEnd('/')
    if (!gatewayUrl.startsWith("https://", ignoreCase = true)) {
      return Result.failure(
        PairingValidationException(
          PairingError.InvalidPairing("Gateway URL must use HTTPS (got '${gatewayUrl.ifBlank { "empty" }}')."),
        ),
      )
    }

    val parsedUrl = gatewayUrl.toHttpUrlOrNull()
      ?: return Result.failure(PairingValidationException(PairingError.InvalidPairing("Gateway URL is malformed.")))

    val token = json.optString("token").trim()
    if (token.isEmpty()) {
      return Result.failure(PairingValidationException(PairingError.InvalidPairing("Missing one-time pairing token in QR.")))
    }

    val fingerprint = json.optString("gateway_public_key_fingerprint")
      .ifBlank { json.optString("gateway_public_key") }
      .ifBlank { json.optString("fingerprint") }
      .trim()

    if (fingerprint.isEmpty() || FingerprintPinVerifier.parseSha256Bytes(fingerprint) == null) {
      return Result.failure(
        PairingValidationException(
          PairingError.InvalidPairing("Missing or invalid SHA-256 gateway fingerprint in QR."),
        ),
      )
    }

    val expiryMillis = parseExpiryMillis(json.opt("expiry"))
    if (expiryMillis != null && expiryMillis < nowEpochMillis) {
      return Result.failure(PairingValidationException(PairingError.ExpiredOrUsedCode))
    }

    return Result.success(
      QrPairingPayload(
        gatewayUrl = parsedUrl.toString().trimEnd('/'),
        token = token,
        gatewayFingerprint = fingerprint,
        expiryEpochMillis = expiryMillis,
      ),
    )
  }

  private fun parseExpiryMillis(raw: Any?): Long? {
    return when (raw) {
      null, JSONObject.NULL -> null
      is Number -> {
        val value = raw.toLong()
        if (value < 10_000_000_000L) value * 1000L else value
      }
      is String -> {
        val text = raw.trim()
        if (text.isEmpty()) return null
        text.toLongOrNull()?.let { num ->
          return if (num < 10_000_000_000L) num * 1000L else num
        }
        runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
      }
      else -> null
    }
  }
}

class PairingValidationException(val pairingError: PairingError) : Exception(pairingError.message)
