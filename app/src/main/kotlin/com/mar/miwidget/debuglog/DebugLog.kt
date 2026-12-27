package com.mar.miwidget.debuglog

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

// 调试日志（批次 3 第一阶段，sonnet 审阅修订）：内存环形缓冲 + filesDir/debuglog.txt 落盘。
// 无 ADB 设备上取日志用：日志页 snapshot() 以文件为主、ring 补尾（进程重启后文件仍在）。
//
// 【写入约定——务必遵守】
// 严禁把以下内容写入 DebugLog（log/dump/snapshot 均适用）：
//  - salt / 加盐密钥（BuildConfig.CHELAILE_SALT、CHELAILE_SALT_KEY 等任何形式的密钥材料）
//  - token / 配额令牌（BuildConfig.QUOTA_TOKEN、Authorization 头）
//  - 完整的带签名 URL（含 query 签名参数的网络请求全链路 URL）
// 需要标识请求时只记 host + path 或截断摘要。单条消息超 [MAX_ENTRY_BYTES] 会被截断。

/** 单条日志记录。 */
data class DebugLogEntry(val atMs: Long, val tag: String, val message: String) {
    override fun toString(): String {
        val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date(atMs))
        return "$ts $tag: $message"
    }
}

/**
 * 全局单例：log() 同时走 logcat、环形缓冲与文件追加。线程安全。
 * 文件路径由 [init] 注入（filesDir），未初始化时仅 ring（单测场景）。
 */
object DebugLog {

    const val CAPACITY = 500
    /** 单条消息截断上限（字节）。 */
    const val MAX_ENTRY_BYTES = 2 * 1024
    /** 落盘文件轮转阈值：超过则保留较新的一半。 */
    const val ROTATE_BYTES = 512 * 1024
    const val FILE_NAME = "debuglog.txt"

    private val lock = Any()
    private val ring = ArrayDeque<DebugLogEntry>(CAPACITY)
    private var logFile: File? = null

    /** 注入落盘目录（filesDir）；传 null 表示脱离文件（单测）。每次调用覆盖（进程内通常只调一次）。 */
    fun init(dir: File?) {
        synchronized(lock) {
            logFile = dir?.let { File(it, FILE_NAME) }
        }
    }

    fun log(tag: String, message: String, priority: Int = Log.DEBUG) {
        val truncated = truncateUtf8(message, MAX_ENTRY_BYTES)
        val entry = DebugLogEntry(System.currentTimeMillis(), tag, truncated)
        Log.println(priority, tag, truncated)
        synchronized(lock) {
            if (ring.size >= CAPACITY) ring.removeFirst()
            ring.addLast(entry)
            appendToFileLocked(entry)
        }
    }

    /** 按 Unicode 码点与 UTF-8 字节预算截断，绝不拆开多字节字符、UTF-16 代理对或输出孤立代理项。 */
    internal fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0 || text.isEmpty()) return ""
        val out = StringBuilder(text.length)
        var usedBytes = 0
        var i = 0
        var droppedOrTruncated = false
        while (i < text.length) {
            val ch = text[i]
            val cp: Int
            val cpBytes: Int
            val step: Int
            if (Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                cp = Character.toCodePoint(ch, text[i + 1])
                cpBytes = 4
                step = 2
            } else if (Character.isSurrogate(ch)) {
                droppedOrTruncated = true
                i++
                continue
            } else {
                cp = ch.code
                cpBytes = when {
                    cp <= 0x7F -> 1
                    cp <= 0x7FF -> 2
                    else -> 3
                }
                step = 1
            }
            if (usedBytes + cpBytes > maxBytes) {
                droppedOrTruncated = true
                break
            }
            usedBytes += cpBytes
            out.append(ch)
            if (step == 2) out.append(text[i + 1])
            i += step
        }
        return if (!droppedOrTruncated) text else out.toString()
    }

    private fun takeCodePoints(text: String, maxCodePoints: Int): String {
        val out = StringBuilder(minOf(text.length, maxCodePoints))
        var count = 0
        var i = 0
        while (i < text.length && count < maxCodePoints) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                out.append(ch).append(text[i + 1])
                count++
                i += 2
            } else if (Character.isSurrogate(ch)) {
                i++
            } else {
                out.append(ch)
                count++
                i++
            }
        }
        return out.toString()
    }

    /**
     * 异常的一行摘要（日志用）：`类名: message`，按码点截断 200 字（不拆代理对、不留孤立代理项）；
     * 抹掉 [secrets]（token 等）与消息里的 URL（只留 `<url>`），保证凭证/带签名 URL 绝不落盘。
     */
    fun brief(e: Throwable, vararg secrets: String?): String {
        var m = e.message ?: ""
        for (s in secrets) if (!s.isNullOrBlank()) m = m.replace(s, "***")
        m = m.replace(Regex("https?://\\S+"), "<url>")
        return "${e.javaClass.simpleName}: ${takeCodePoints(m, 200)}"
    }

    /** 当前快照（旧→新）：文件为主，ring 中文件没有的尾部条目补在后（单锁保证读写/轮转/清空原子一致）。 */
    fun snapshot(): List<DebugLogEntry> = synchronized(lock) {
        val fileLines = readFileLinesLocked()
        val fileEntries = fileLines.mapNotNull(::parseLine)
        val fileSet = fileLines.toHashSet()
        val ringTail = ring.toList().filter { it.toString() !in fileSet }
        fileEntries + ringTail
    }

    /** 全部文本（旧→新，每行一条）。 */
    fun dump(): String = snapshot().joinToString("\n") { it.toString() }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            runCatching<Unit> { logFile?.delete() }.getOrDefault(Unit)
        }
    }

    // ---------- 文件落盘（调用方必须持有 [lock]） ----------

    private fun appendToFileLocked(entry: DebugLogEntry) {
        val f = logFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            if (f.exists() && f.length() > ROTATE_BYTES) rotateLocked(f)
            f.appendText(entry.toString() + "\n")
        }.getOrDefault(Unit)
    }

    /** 轮转：>512KB 时保留较新的一半（按行从后半起）。 */
    private fun rotateLocked(f: File) {
        val lines = f.readLines()
        if (lines.isEmpty()) return
        val kept = lines.drop(lines.size / 2)
        f.writeText(kept.joinToString("\n", postfix = "\n"))
    }

    private fun readFileLinesLocked(): List<String> = runCatching {
        val f = logFile ?: return emptyList()
        if (!f.exists()) emptyList() else f.readLines().filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun parseLine(line: String): DebugLogEntry? = runCatching {
        // 格式 "MM-dd HH:mm:ss.SSS tag: message"；年份缺失以 1970 占位（仅展示用，不参与跨年比较）
        val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).parse(line.take(18)) ?: return null
        val rest = line.drop(19)
        val idx = rest.indexOf(": ")
        if (idx <= 0) return null
        DebugLogEntry(atMs = ts.time, tag = rest.take(idx), message = rest.drop(idx + 2))
    }.getOrNull()
}
