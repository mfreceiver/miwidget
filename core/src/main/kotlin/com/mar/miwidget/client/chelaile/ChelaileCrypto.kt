package com.mar.miwidget.client.chelaile

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/**
 * chelaile 协议的两个可复刻算法：请求参数 MD5 签名 + 响应 AES-256-ECB 解密。
 * salt 与 AES key 由调用方注入（core 不含明文常量；生产端来自 BuildConfig / local.properties）。
 */
data class SaltAndKey(
    /** 请求参数签名追加 salt。 */
    val signSalt: String,
    /** encryptResult 解密 key（32 字节 ASCII，AES-256）。 */
    val aesKey: String,
)

object ChelaileCrypto {

    /**
     * 参数签名：按插入顺序拼 `"k"="v"&"k"="v"` 后追加 salt，取 MD5 hex。
     * params 必须是保持插入顺序的 Map（LinkedHashMap）。
     */
    fun cryptoSign(params: Map<String, String>, salt: String): String {
        val str = params.entries.joinToString("&") { "\"${it.key}\"=\"${it.value}\"" } + salt
        return md5Hex(str)
    }

    /** encryptResult 解密：Base64 → AES-256-ECB（PKCS5Padding）→ UTF-8 字符串。 */
    fun decryptResult(encryptResult: String, aesKey: String): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey.toByteArray(Charsets.UTF_8), "AES"))
        val plain = cipher.doFinal(Base64.getDecoder().decode(encryptResult))
        return String(plain, Charsets.UTF_8)
    }

    fun md5Hex(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
