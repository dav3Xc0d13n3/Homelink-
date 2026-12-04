package com.example.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.pairing.DeviceIdentity
import com.example.pairing.PairedGatewayConfig
import com.wireguard.crypto.KeyPair
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Context.secureVaultDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "homelink_secure_vault",
)

class KeystoreSecureVault(private val context: Context) {

  private object Keys {
    val DEVICE_ID = stringPreferencesKey("device_id")
    val DEVICE_NAME = stringPreferencesKey("device_name")
    val WG_PUBLIC_KEY = stringPreferencesKey("wg_public_key")
    val WG_PRIVATE_KEY_ENC = stringPreferencesKey("wg_private_key_enc")
    val PAIRED_GATEWAY_ENC = stringPreferencesKey("paired_gateway_enc")
  }

  suspend fun ensureDeviceIdentityInitialized(): DeviceIdentity = withContext(Dispatchers.IO) {
    val prefs = context.secureVaultDataStore.data.first()
    val existingId = prefs[Keys.DEVICE_ID]
    val existingName = prefs[Keys.DEVICE_NAME]
    val existingPub = prefs[Keys.WG_PUBLIC_KEY]
    val existingPrivEnc = prefs[Keys.WG_PRIVATE_KEY_ENC]

    if (!existingId.isNullOrBlank() &&
      !existingName.isNullOrBlank() &&
      !existingPub.isNullOrBlank() &&
      !existingPrivEnc.isNullOrBlank()
    ) {
      return@withContext DeviceIdentity(
        deviceId = existingId,
        deviceName = existingName,
        publicKeyBase64 = existingPub,
        hasPrivateKey = true,
      )
    }

    val deviceId = existingId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
    val deviceName = existingName?.takeIf { it.isNotBlank() } ?: defaultDeviceName()

    val (publicKeyB64, encryptedPrivateKeyB64) = if (!existingPub.isNullOrBlank() && !existingPrivEnc.isNullOrBlank()) {
      existingPub to existingPrivEnc
    } else {
      val keyPair = KeyPair()
      val privB64 = keyPair.privateKey.toBase64()
      val pubB64 = keyPair.publicKey.toBase64()
      val encrypted = encryptWithKeystore(privB64.toByteArray(Charsets.UTF_8))
      pubB64 to encrypted
    }

    context.secureVaultDataStore.edit { mutable ->
      mutable[Keys.DEVICE_ID] = deviceId
      mutable[Keys.DEVICE_NAME] = deviceName
      mutable[Keys.WG_PUBLIC_KEY] = publicKeyB64
      mutable[Keys.WG_PRIVATE_KEY_ENC] = encryptedPrivateKeyB64
    }

    DeviceIdentity(
      deviceId = deviceId,
      deviceName = deviceName,
      publicKeyBase64 = publicKeyB64,
      hasPrivateKey = true,
    )
  }

  suspend fun getDeviceIdentitySnapshot(): DeviceIdentity = withContext(Dispatchers.IO) {
    val prefs = context.secureVaultDataStore.data.first()
    DeviceIdentity(
      deviceId = prefs[Keys.DEVICE_ID] ?: "",
      deviceName = prefs[Keys.DEVICE_NAME] ?: defaultDeviceName(),
      publicKeyBase64 = prefs[Keys.WG_PUBLIC_KEY] ?: "",
      hasPrivateKey = !prefs[Keys.WG_PRIVATE_KEY_ENC].isNullOrBlank(),
    )
  }

  suspend fun updateDeviceName(newName: String): DeviceIdentity = withContext(Dispatchers.IO) {
    val cleaned = newName.trim().take(40).ifBlank { defaultDeviceName() }
    context.secureVaultDataStore.edit { mutable ->
      mutable[Keys.DEVICE_NAME] = cleaned
    }
    getDeviceIdentitySnapshot()
  }

  suspend fun getPrivateKeyBase64(): String? = withContext(Dispatchers.IO) {
    val enc = context.secureVaultDataStore.data.first()[Keys.WG_PRIVATE_KEY_ENC] ?: return@withContext null
    runCatching {
      String(decryptWithKeystore(enc), Charsets.UTF_8)
    }.getOrNull()
  }

  suspend fun savePairedGateway(config: PairedGatewayConfig) = withContext(Dispatchers.IO) {
    val json = JSONObject().apply {
      put("gateway_name", config.gatewayName)
      put("gateway_url", config.gatewayUrl)
      put("gateway_public_key", config.gatewayPublicKey)
      put("gateway_fingerprint", config.gatewayFingerprint)
      put("endpoint", config.endpoint)
      put("tunnel_ip", config.tunnelIp)
      put("dns", JSONArray(config.dnsServers))
      put("session_expires_at", config.sessionExpiresAtIso)
      put("paired_at_epoch_ms", config.pairedAtEpochMillis)
      put("is_relay", config.isRelayEndpoint)
      if (config.relayLinkPort != null) {
        put("relay_link_port", config.relayLinkPort)
      }
    }
    val encrypted = encryptWithKeystore(json.toString().toByteArray(Charsets.UTF_8))
    context.secureVaultDataStore.edit { mutable ->
      mutable[Keys.PAIRED_GATEWAY_ENC] = encrypted
    }
  }

  suspend fun getPairedGateway(): PairedGatewayConfig? = withContext(Dispatchers.IO) {
    val enc = context.secureVaultDataStore.data.first()[Keys.PAIRED_GATEWAY_ENC] ?: return@withContext null
    runCatching {
      val raw = String(decryptWithKeystore(enc), Charsets.UTF_8)
      val json = JSONObject(raw)
      val dnsJson = json.optJSONArray("dns") ?: JSONArray()
      val dnsList = buildList {
        for (i in 0 until dnsJson.length()) {
          val entry = dnsJson.optString(i).trim()
          if (entry.isNotEmpty()) add(entry)
        }
      }
      PairedGatewayConfig(
        gatewayName = json.optString("gateway_name", "Home Gateway"),
        gatewayUrl = json.optString("gateway_url"),
        gatewayPublicKey = json.optString("gateway_public_key"),
        gatewayFingerprint = json.optString("gateway_fingerprint"),
        endpoint = json.optString("endpoint"),
        tunnelIp = json.optString("tunnel_ip"),
        dnsServers = dnsList,
        sessionExpiresAtIso = json.optString("session_expires_at"),
        pairedAtEpochMillis = json.optLong("paired_at_epoch_ms", 0L),
        isRelayEndpoint = json.optBoolean("is_relay", false),
        relayLinkPort = json.optInt("relay_link_port", 0).takeIf { it > 0 },
      )
    }.getOrNull()
  }

  suspend fun unpairAndDeleteKeysAndConfig(): DeviceIdentity = withContext(Dispatchers.IO) {
    context.secureVaultDataStore.edit { mutable ->
      mutable.remove(Keys.WG_PRIVATE_KEY_ENC)
      mutable.remove(Keys.WG_PUBLIC_KEY)
      mutable.remove(Keys.PAIRED_GATEWAY_ENC)
      mutable.remove(Keys.DEVICE_ID)
    }
    runCatching {
      val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
      if (keyStore.containsAlias(KEYSTORE_ALIAS)) {
        keyStore.deleteEntry(KEYSTORE_ALIAS)
      }
    }
    getDeviceIdentitySnapshot()
  }

  private fun encryptWithKeystore(plaintext: ByteArray): String {
    val secretKey = getOrCreateMasterKey()
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, secretKey)
    val iv = cipher.iv
    val ciphertext = cipher.doFinal(plaintext)
    val combined = ByteArray(1 + iv.size + ciphertext.size)
    combined[0] = iv.size.toByte()
    System.arraycopy(iv, 0, combined, 1, iv.size)
    System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
    return Base64.encodeToString(combined, Base64.NO_WRAP)
  }

  private fun decryptWithKeystore(encoded: String): ByteArray {
    val combined = Base64.decode(encoded, Base64.NO_WRAP)
    val ivLen = combined[0].toInt() and 0xFF
    require(ivLen in 12..16 && combined.size > 1 + ivLen) { "Corrupted encrypted payload" }
    val iv = combined.copyOfRange(1, 1 + ivLen)
    val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
    val secretKey = getOrCreateMasterKey()
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
    return cipher.doFinal(ciphertext)
  }

  private fun getOrCreateMasterKey(): SecretKey {
    val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    val existing = (keyStore.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    if (existing != null) return existing

    val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
    val spec = KeyGenParameterSpec.Builder(
      KEYSTORE_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .setRandomizedEncryptionRequired(true)
      .build()
    keyGenerator.init(spec)
    return keyGenerator.generateKey()
  }

  private fun defaultDeviceName(): String {
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
      .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    val model = Build.MODEL.orEmpty().trim()
    val raw = if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model"
    return raw.trim().ifBlank { "Android Phone" }.take(32)
  }

  private companion object {
    const val ANDROID_KEYSTORE = "AndroidKeyStore"
    const val KEYSTORE_ALIAS = "homelink_keystore_master_v1"
    const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    const val GCM_TAG_BITS = 128
  }
}
