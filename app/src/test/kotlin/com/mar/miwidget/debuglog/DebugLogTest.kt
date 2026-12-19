package com.mar.miwidget.debuglog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

// 批次 3 第一阶段（sonnet 审阅修订）：环形上限 / 单条截断 / 落盘 + 轮转 / snapshot 合并。

class DebugLogTest {

    private fun freshDebugLog(): Pair<DebugLog, java.nio.file.Path> {
        val dir = Files.createTempDirectory("debuglog")
        val instance = DebugLog
        instance.clear()
        return instance to dir
    }

    @Test
    fun `环形缓冲超过 CAPACITY 丢最旧`() {
        val (log, _) = freshDebugLog()
        log.init(null) // 只测 ring
        repeat(DebugLog.CAPACITY + 100) { log.log("T", "msg-$it") }
        val snap = log.snapshot()
        assertEquals(DebugLog.CAPACITY, snap.size)
        assertFalse(snap.any { it.message == "msg-0" })
        assertTrue(snap.any { it.message == "msg-${DebugLog.CAPACITY + 99}" })
    }

    @Test
    fun `单条超 2KB 截断`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        val long = "x".repeat(10 * 1024)
        log.log("T", long)
        val entry = log.snapshot().last()
        assertTrue(entry.message.toByteArray().size <= DebugLog.MAX_ENTRY_BYTES + 16)
        assertFalse(log.dump().contains("x".repeat(DebugLog.MAX_ENTRY_BYTES + 1)))
    }

    @Test
    fun `落盘追加且轮转保留较新一半`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        val file = dir.resolve(DebugLog.FILE_NAME).toFile()
        // 每条约 1.5KB（低于 2KB 截断），写 400 条 ≈ 600KB > 512KB 触发轮转
        repeat(400) { log.log("T", "%04d-".format(it) + "y".repeat(1500)) }
        assertTrue(file.exists())
        assertTrue("rotation should cap file near threshold, was ${file.length()}", file.length() <= DebugLog.ROTATE_BYTES + 8 * 1024)
        val text = file.readText()
        // 最早批条目应已被轮转掉，较新的还在
        assertFalse(text.contains("0000-"))
        assertTrue(text.contains("0199-"))
        // snapshot（文件为主 ring 补尾）包含最新条目
        assertTrue(log.snapshot().any { it.message.contains("0199-") })
    }

    @Test
    fun `snapshot 合并文件与 ring 去重`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        log.log("T", "in-file")
        val snap1 = log.snapshot()
        assertEquals(1, snap1.size)
        // 再次 snapshot 不应因 ring 补尾而重复
        val snap2 = log.snapshot()
        assertEquals(1, snap2.size)
        assertEquals("in-file", snap2.single().message)
    }

    @Test
    fun `clear 清空 ring 与文件`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        log.log("T", "a")
        log.clear()
        assertTrue(log.snapshot().isEmpty())
        assertFalse(dir.resolve(DebugLog.FILE_NAME).toFile().exists())
    }

    @Test
    fun `未初始化时仅 ring 可用`() {
        val (log, _) = freshDebugLog()
        log.init(null) // 脱离文件
        log.log("T", "ring-only") // 不应抛异常
        assertEquals(1, log.snapshot().size)
    }

    @Test
    fun `brief 抹掉 token 与 URL 且截断`() {
        val e = java.io.IOException("GET https://h.example/status/upstream?schema=2&sign=abc failed, Bearer tok-123 rejected")
        val b = DebugLog.brief(e, "tok-123")
        assertTrue(b, b.startsWith("IOException: "))
        assertTrue(b, !b.contains("tok-123"))
        assertTrue(b, !b.contains("sign=abc"))
        assertTrue(b, b.contains("<url>"))
        assertTrue(DebugLog.brief(RuntimeException("x".repeat(1000))).length < 240)
    }

    @Test
    fun `多字节 UTF8 与代理对跨 2KB 边界截断不产生 UFFFD 或半个代理字符`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        // 每字 3 字节中文与 4 字节 emoji 跨 2048 边界（加前缀微调偏移覆盖所有字节余数）
        for (pad in 0..3) {
            val chinese = "a".repeat(pad) + "测".repeat(800)
            log.log("T", chinese)
            val msg1 = log.snapshot().last().message
            assertTrue("byte length exceeded: ${msg1.toByteArray(Charsets.UTF_8).size}", msg1.toByteArray(Charsets.UTF_8).size <= DebugLog.MAX_ENTRY_BYTES)
            assertFalse("found U+FFFD in chinese truncation pad=$pad", msg1.contains('\uFFFD'))

            val emoji = "a".repeat(pad) + "🚌".repeat(600)
            log.log("T", emoji)
            val msg2 = log.snapshot().last().message
            assertTrue("byte length exceeded: ${msg2.toByteArray(Charsets.UTF_8).size}", msg2.toByteArray(Charsets.UTF_8).size <= DebugLog.MAX_ENTRY_BYTES)
            assertFalse("found U+FFFD in emoji truncation pad=$pad", msg2.contains('\uFFFD'))
            for (idx in msg2.indices) {
                val ch = msg2[idx]
                if (Character.isHighSurrogate(ch)) {
                    assertTrue("dangling high surrogate", idx + 1 < msg2.length && Character.isLowSurrogate(msg2[idx + 1]))
                } else if (Character.isLowSurrogate(ch)) {
                    assertTrue("dangling low surrogate", idx > 0 && Character.isHighSurrogate(msg2[idx - 1]))
                }
            }
        }
    }

    @Test
    fun `并发写入 轮转与 snapshot 读取无异常且条目完整`() {
        val (log, dir) = freshDebugLog()
        log.init(dir.toFile())
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val payload = "z".repeat(1200)
        val writers = (0 until 4).map { tid ->
            Thread {
                runCatching {
                    repeat(150) { i -> log.log("W$tid", "$tid-$i-$payload") }
                }.onFailure { errors += it }
            }
        }
        val readers = (0 until 2).map {
            Thread {
                runCatching {
                    repeat(80) {
                        val snap = log.snapshot()
                        assertTrue(snap.all { it.tag.startsWith("W") && it.message.isNotEmpty() })
                        log.dump()
                    }
                }.onFailure { errors += it }
            }
        }
        (writers + readers).forEach { it.start() }
        (writers + readers).forEach { it.join(15_000) }
        assertTrue("unexpected concurrency errors: $errors", errors.isEmpty())
        val finalSnap = log.snapshot()
        assertTrue(finalSnap.isNotEmpty())
        assertTrue(finalSnap.all { it.tag.startsWith("W") })
    }

    @Test
    fun `brief 与 truncateUtf8 不保留或拆分孤立代理项`() {
        fun assertNoLoneSurrogates(s: String) {
            assertFalse("found U+FFFD in $s", s.contains('\uFFFD'))
            for (idx in s.indices) {
                val ch = s[idx]
                if (Character.isHighSurrogate(ch)) {
                    assertTrue("dangling high surrogate at $idx", idx + 1 < s.length && Character.isLowSurrogate(s[idx + 1]))
                } else if (Character.isLowSurrogate(ch)) {
                    assertTrue("dangling low surrogate at $idx", idx > 0 && Character.isHighSurrogate(s[idx - 1]))
                }
            }
        }

        val atBoundary = "a".repeat(199) + "😀"
        val brief1 = DebugLog.brief(RuntimeException(atBoundary))
        assertNoLoneSurrogates(brief1)
        assertTrue("expected emoji preserved when within 200 code points", brief1.endsWith("😀"))

        val pastBoundary = "a".repeat(200) + "😀"
        val brief2 = DebugLog.brief(RuntimeException(pastBoundary))
        assertNoLoneSurrogates(brief2)
        assertEquals("RuntimeException: " + "a".repeat(200), brief2)

        val loneHighInput = "a".repeat(199) + "\uD83D" + "b"
        val truncated = DebugLog.truncateUtf8(loneHighInput, DebugLog.MAX_ENTRY_BYTES)
        assertNoLoneSurrogates(truncated)
        assertEquals("a".repeat(199) + "b", truncated)
    }
}
