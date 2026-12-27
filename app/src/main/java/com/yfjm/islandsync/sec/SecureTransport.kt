package com.yfjm.islandsync.sec

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 岛际通 2.0 安全层。
 *
 * - 设备身份：本地生成的 EC P-256 密钥对（只用于配对握手）
 * - 房间：32 字节 AES-256 房间密钥；所有正常 all/del/get/put/ota 帧都用它 AES-GCM 加密
 * - 配对：ECDH 派生 pairKey；两边显示相同的 6 位验证码；确认后再用 pairKey 加密下发 roomKey
 * - 发现：短 id + 公钥 + 是否有房间，不含媒体数据
 */
object SecureTransport {
    private const val TAG = "IslandSync/Sec"
    private const val ID_FILE = "sec_identity.json"
    private const val ROOM_FILE = "sec_room.key"
    private const val PAIRS_FILE = "sec_pairs.json"
    private const val GCM_IV = 12
    private const val GCM_TAG_BITS = 128
    private const val MAX_PLAIN = 16384
    private val rnd = SecureRandom()
    private var privateKey: PrivateKey? = null
    private var publicKey: PublicKey? = null
    private var roomKey: ByteArray? = null
    private val pairs = mutableMapOf<String, String>() // model -> peer public key base64

    // ---------------- 初始化 / 身份 ----------------

    fun init(context: Context) {
        val dir = context.applicationContext.filesDir
        val idFile = File(dir, ID_FILE)
        if (idFile.isFile) {
            runCatching {
                val o = JSONObject(idFile.readText())
                val kf = KeyFactory.getInstance("EC")
                privateKey = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(o.getString("priv"), Base64.NO_WRAP)))
                publicKey = kf.generatePublic(X509EncodedKeySpec(Base64.decode(o.getString("pub"), Base64.NO_WRAP)))
            }.onFailure { Log.w(TAG, "load identity failed: ${it.message}") }
        }
        if (privateKey == null || publicKey == null) {
            generateIdentity()
            idFile.writeText(JSONObject().apply {
                put("priv", Base64.encodeToString(privateKey!!.encoded, Base64.NO_WRAP))
                put("pub", Base64.encodeToString(publicKey!!.encoded, Base64.NO_WRAP))
            }.toString())
        }
        roomKey = File(dir, ROOM_FILE).takeIf { it.isFile }?.readBytes()?.takeIf { it.size == 32 }
        loadPairs(dir)
    }

    private fun generateIdentity() {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        privateKey = kp.private
        publicKey = kp.public
    }

    fun publicKeyBase64(): String? = publicKey?.let {
        Base64.encodeToString(it.encoded, Base64.NO_WRAP)
    }

    fun hasRoom(): Boolean = roomKey != null

    fun roomKeyBytes(): ByteArray? = roomKey

    // ---------------- 房间密钥 ----------------

    fun generateRoomKey(): ByteArray {
        val key = ByteArray(32).also { rnd.nextBytes(it) }
        roomKey = key
        return key
    }

    fun setRoomKey(key: ByteArray) {
        if (key.size == 32) roomKey = key
    }

    fun saveRoomKey(context: Context) {
        roomKey?.let { File(context.applicationContext.filesDir, ROOM_FILE).writeBytes(it) }
    }

    fun clearRoom() {
        roomKey = null
    }

    // ---------------- 已配对公钥 ----------------

    private fun loadPairs(dir: File) {
        val f = File(dir, PAIRS_FILE)
        if (!f.isFile) return
        runCatching {
            val o = JSONObject(f.readText())
            pairs.clear()
            o.keys().forEach { k -> pairs[k] = o.optString(k, "") }
        }
    }

    private fun savePairs(dir: File) {
        val o = JSONObject()
        pairs.forEach { (k, v) -> o.put(k, v) }
        File(dir, PAIRS_FILE).writeText(o.toString())
    }

    fun addPair(context: Context, model: String, peerPublicKeyBase64: String) {
        pairs[model] = peerPublicKeyBase64
        savePairs(context.applicationContext.filesDir)
    }

    fun pairedModels(): Set<String> = pairs.keys.toSet()

    // ---------------- ECDH / HKDF ----------------

    fun deriveSharedSecret(peerPublicKeyBase64: String): ByteArray? {
        val mine = privateKey ?: return null
        return runCatching {
            val pub = KeyFactory.getInstance("EC").generatePublic(
                X509EncodedKeySpec(Base64.decode(peerPublicKeyBase64, Base64.NO_WRAP))
            )
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(mine)
            ka.doPhase(pub, true)
            ka.generateSecret()
        }.getOrNull()
    }

    /** pairKey = HKDF-SHA256(shared, salt = initNonce || respNonce, info = "islandsync/2.0/pair") */
    fun derivePairKey(shared: ByteArray, initNonce: ByteArray, respNonce: ByteArray): ByteArray {
        val prk = hmacSha256(ByteArray(32), shared)
        return hmacSha256(prk, initNonce + respNonce + "islandsync/2.0/pair".toByteArray())
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    // ---------------- 验证码 / 确认 ----------------

    fun sas(pairKey: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-256").digest(pairKey + "sas".toByteArray())
        val n = (((h[0].toInt() and 0xFF) shl 24) or
            ((h[1].toInt() and 0xFF) shl 16) or
            ((h[2].toInt() and 0xFF) shl 8) or
            (h[3].toInt() and 0xFF)) and 0x7FFFFFFF
        return "%06d".format(n % 1000000)
    }

    fun confirmMac(pairKey: ByteArray, sid: String): String {
        val mac = hmacSha256(pairKey, "confirm|$sid".toByteArray())
        return Base64.encodeToString(mac, Base64.NO_WRAP)
    }

    // ---------------- 对称加解密 ----------------

    private fun encryptWithKey(key: ByteArray, plain: ByteArray): String? = runCatching {
        val iv = ByteArray(GCM_IV).also { rnd.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        Base64.encodeToString(iv + cipher.doFinal(plain), Base64.NO_WRAP)
    }.getOrNull()

    private fun decryptWithKey(key: ByteArray, b64: String): ByteArray? = runCatching {
        val all = Base64.decode(b64, Base64.NO_WRAP)
        if (all.size < GCM_IV + 16) return null
        val iv = all.copyOfRange(0, GCM_IV)
        val ct = all.copyOfRange(GCM_IV, all.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val pt = cipher.doFinal(ct)
        if (pt.size > MAX_PLAIN) null else pt
    }.getOrNull()

    /** 普通链路帧：用 roomKey 加密（base64） */
    fun sealRoom(json: String): String? {
        val key = roomKey ?: return null
        return encryptWithKey(key, json.toByteArray(Charsets.UTF_8))
    }

    fun openRoom(b64: String): String? {
        val key = roomKey ?: return null
        return decryptWithKey(key, b64)?.toString(Charsets.UTF_8)
    }

    /** 配对期间用 pairKey 加密 roomKey */
    fun sealWithPairKey(pairKey: ByteArray, json: String): String? =
        encryptWithKey(pairKey, json.toByteArray(Charsets.UTF_8))

    fun openWithPairKey(pairKey: ByteArray, b64: String): String? =
        decryptWithKey(pairKey, b64)?.toString(Charsets.UTF_8)
}
