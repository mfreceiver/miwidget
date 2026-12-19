package com.mar.miwidget.client.chelaile

import org.junit.Test
import org.junit.Assert.assertEquals
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.util.Base64

/** 签名与解密算法测试（salt/key 用假常量）。 */
class ChelaileCryptoTest {

    private val fakeSalt = "TESTSALT"
    private val fakeKey = "0123456789abcdef0123456789abcdef" // 32 字节 ASCII → AES-256

    @Test
    fun `cryptoSign 按插入顺序拼 k=v 后接 salt 取 MD5`() {
        val params = linkedMapOf("a" to "1", "b" to "2")
        // md5("\"a\"=\"1\"&\"b\"=\"2\"TESTSALT") 预计算向量
        assertEquals("1a974e97b829f357b0b1c56d178044d2",
            ChelaileCrypto.cryptoSign(params, fakeSalt))
    }

    @Test
    fun `参数顺序影响签名`() {
        val p1 = linkedMapOf("a" to "1", "b" to "2")
        val p2 = linkedMapOf("b" to "2", "a" to "1")
        org.junit.Assert.assertNotEquals(
            ChelaileCrypto.cryptoSign(p1, fakeSalt),
            ChelaileCrypto.cryptoSign(p2, fakeSalt),
        )
    }

    @Test
    fun `decryptResult 解出 AES-256-ECB 加密的 JSON`() {
        val plaintext = """{"buses":[{"travels":[{"travelTime":120}]}]}"""
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(fakeKey.toByteArray(), "AES"))
        val encrypted = Base64.getEncoder()
            .encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)))
        assertEquals(plaintext, ChelaileCrypto.decryptResult(encrypted, fakeKey))
    }

    @Test
    fun `md5Hex 与已知向量一致`() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", ChelaileCrypto.md5Hex(""))
    }
}
