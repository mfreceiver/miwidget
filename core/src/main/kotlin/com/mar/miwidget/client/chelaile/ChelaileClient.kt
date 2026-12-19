package com.mar.miwidget.client.chelaile

import com.mar.miwidget.client.StrictJson
import com.mar.miwidget.client.executeCancellable
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.GeneralSecurityException
import kotlin.math.abs
import kotlin.math.floor

/**
 * chelaile `bus/line!encryptedBusDetail.action` 直调客户端。
 *
 * - 请求参数 = DEFAULT_PARAMS（固定顺序）+ 增量参数（调用给定顺序），追加 cryptoSign。
 * - 请求头仿微信小程序（取值见 [HEADERS]），但**不含**手写
 *   Accept-Encoding / Host / Connection——OkHttp 自管 gzip 与连接。
 * - 响应取 jsonr：code==0 才算成功；data.encryptResult 存在时先 Base64+AES-256-ECB 解密再解析。
 * - 纯 Kotlin / JVM，无 Android 依赖。
 */
class ChelaileClient(
    private val saltAndKey: SaltAndKey,
    baseUrl: String = DEFAULT_BASE_URL,
    private val http: okhttp3.OkHttpClient = defaultHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    /** 诊断仅使用固定请求名及数字状态码，避免暴露签名、坐标或上游自由文本。 */
    private val log: (String) -> Unit = {},
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://web.chelaile.net.cn/api"

        /** 固定默认参数（顺序即签名顺序，复刻 chelaile-mcp src/constants.ts DEFAULT_PARAMS）。 */
        val DEFAULT_PARAMS: Map<String, String> = linkedMapOf(
            "s" to "h5",
            "wxs" to "wx_app",
            "sign" to "1",
            "h5RealData" to "1",
            "v" to "3.11.28",
            "src" to "weixinapp_cx",
            "ctm_mp" to "mp_wx",
            "vc" to "2",
            "favoriteGray" to "1",
            "gpstype" to "wgs",
            "geo_type" to "wgs",
            "scene" to "1256",
        )

        /** 仿微信小程序请求头；Accept-Encoding / Host / Connection 交给 OkHttp。 */
        val HEADERS: Map<String, String> = linkedMapOf(
            "User-Agent" to ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/132.0.0.0 Safari/537.36 MicroMessenger/7.0.20.1781" +
                "(0x6700143B) NetType/WIFI MiniProgramEnv/Windows WindowsWechat/WMPF " +
                "WindowsWechat(0x63090a13) UnifiedPCWindowsWechat(0xf254160a) XWEB/18055"),
            "xweb_xhr" to "1",
            "Content-Type" to "text",
            "Accept" to "*/*",
            "Sec-Fetch-Site" to "cross-site",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Dest" to "empty",
            "Referer" to "https://servicewechat.com/wx71d589ea01ce3321/814/page-frame.html",
            "Accept-Language" to "zh-CN,zh;q=0.9",
        )

        fun defaultHttpClient(): okhttp3.OkHttpClient =
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(java.time.Duration.ofSeconds(10))
                .readTimeout(java.time.Duration.ofSeconds(15))
                .writeTimeout(java.time.Duration.ofSeconds(10))
                // 单次尝试硬上限 15s（TODO #6）：connect 10s / read 15s 基础上再封顶总时长。
                .callTimeout(java.time.Duration.ofSeconds(15))
                .build()
    }

    private val endpoint = "$baseUrl/bus/line!encryptedBusDetail.action"

    /**
     * 查询一条线路在指定站的实时到站（对应 bus_get_line_realtime）——同步版：阻塞调用线程，不可取消。
     * 协程内请用 [queryLine]（可取消，异常约定见那里）。
     */
    fun fetchRealtime(req: LineRealtimeRequest): LineRealtime =
        callFor(req).execute().use(::readResponse)

    /** 组好参数、签名与请求头的完整请求（[fetchRealtime] 与 [queryLine] 共用）。 */
    internal fun buildRequest(req: LineRealtimeRequest): okhttp3.Request {
        val params = buildParams(req)
        val signed = LinkedHashMap(params)
        signed["cryptoSign"] = ChelaileCrypto.cryptoSign(params, saltAndKey.signSalt)

        val base = endpoint.toHttpUrlOrNull()
            ?: throw ChelaileException("bad endpoint url: $endpoint")
        val url = base.newBuilder().apply {
            signed.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()

        return okhttp3.Request.Builder().url(url).apply {
            HEADERS.forEach { (k, v) -> header(k, v) }
        }.get().build()
    }

    /** 为一次查询新建 Call；响应由调用方负责关闭（`execute().use` 或 [executeCancellable]）。 */
    internal fun callFor(req: LineRealtimeRequest): okhttp3.Call {
        log("GET bus detail")
        return http.newCall(buildRequest(req))
    }

    /**
     * 读取并解析响应（不关闭 Response，由外层 `use` 关闭）：
     * 非 2xx → [ChelaileHttpException]；空 body → `ChelaileException("empty body")`；
     * 上游 code 非 0 / 解密 / JSON 结构失败 → [ChelaileException]；网络层异常原样抛出。
     */
    internal fun readResponse(resp: okhttp3.Response): LineRealtime {
        log("HTTP ${resp.code}")
        if (!resp.isSuccessful) throw ChelaileHttpException(resp.code)
        val body = resp.body?.string() ?: throw ChelaileException("empty body")
        return parseEnvelope(body)
    }

    /** 组装完整请求参数（顺序敏感：DEFAULT_PARAMS 在前，增量按固定顺序）。 */
    internal fun buildParams(req: LineRealtimeRequest): LinkedHashMap<String, String> {
        val p = LinkedHashMap<String, String>(DEFAULT_PARAMS)
        p["cshow"] = "busDetail"
        p["specail"] = "0"
        p["specialType"] = "undefined"
        p["cityId"] = req.cityId
        p["localCityId"] = req.cityId
        p["lineId"] = req.lineId
        p["targetOrder"] = req.targetOrder.toString()
        p["specialTargetOrder"] = req.targetOrder.toString()
        p["stationId"] = req.stationId
        p["lat"] = req.lat.toString()
        p["lng"] = req.lng.toString()
        p["geo_lat"] = req.lat.toString()
        p["geo_lng"] = req.lng.toString()
        p["userId"] = ""
        p["h5Id"] = ""
        p["unionId"] = ""
        p["accountId"] = ""
        p["secret"] = ""
        return p
    }

    /** 解析响应信封：截取首个 '{' 起的配对 JSON，校验 jsonr.code==0，处理 encryptResult 并走统一结构校验。 */
    internal fun parseEnvelope(raw: String): LineRealtime {
        val envelopeJson = extractFirstJson(raw)
            ?: throw ChelaileException("upstream response is not JSON")
        val envelopeObj = decodeJsonObject(envelopeJson, "envelope")
        val jsonrObj = envelopeObj["jsonr"] as? JsonObject
            ?: throw ChelaileException("upstream response missing jsonr")
        val jsonr = decodeDto(Jsonr.serializer(), jsonrObj, "jsonr")
        if (jsonr.code != 0 && jsonr.status != "00") {
            val status = jsonr.status?.takeIf { it.length == 2 && it.all { digit -> digit in '0'..'9' } }
            log("upstream error code=${jsonr.code} status=${status ?: "unknown"}")
            throw ChelaileException("upstream code=${jsonr.code} status=${jsonr.status}")
        }
        val dataObj = jsonrObj["data"] as? JsonObject
            ?: throw ChelaileException("upstream response missing jsonr.data")

        val detailObj = unwrapDataObject(dataObj)
        return mapDetailObject(detailObj)
    }

    private fun unwrapDataObject(dataObj: JsonObject): JsonObject {
        val rawEncrypt = dataObj["encryptResult"] ?: return dataObj
        if (rawEncrypt is JsonNull) return dataObj
        val cipherText = (rawEncrypt as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ChelaileException("invalid encryptResult")
        if (cipherText.isEmpty()) return dataObj
        val decrypted = try {
            ChelaileCrypto.decryptResult(cipherText, saltAndKey.aesKey)
        } catch (e: IllegalArgumentException) {
            throw ChelaileException("decrypt failed", e)
        } catch (e: GeneralSecurityException) {
            throw ChelaileException("decrypt failed", e)
        }
        return decodeJsonObject(decrypted, "decrypted data")
    }

    private fun decodeJsonObject(raw: String, stage: String): JsonObject {
        val elem = try {
            if (!json.configuration.isLenient) {
                StrictJson.validate(raw)
            }
            json.parseToJsonElement(raw)
        } catch (e: SerializationException) {
            throw ChelaileException("invalid $stage JSON", e)
        } catch (e: IllegalArgumentException) {
            throw ChelaileException("invalid $stage JSON", e)
        }
        return elem as? JsonObject ?: throw ChelaileException("$stage is not JSON object")
    }

    private fun <T> decodeDto(serializer: DeserializationStrategy<T>, obj: JsonObject, stage: String): T = try {
        json.decodeFromJsonElement(serializer, obj)
    } catch (e: SerializationException) {
        throw ChelaileException("invalid $stage schema", e)
    } catch (e: IllegalArgumentException) {
        throw ChelaileException("invalid $stage schema", e)
    }

    private fun mapDetailObject(detailObj: JsonObject): LineRealtime {
        val buses = detailObj["buses"] as? JsonArray
            ?: throw ChelaileException("upstream detail missing buses array")
        if (buses.any { it !is JsonObject }) {
            throw ChelaileException("upstream detail contains non-object bus entry")
        }
        return mapDetail(decodeDto(BusDetailData.serializer(), detailObj, "detail"))
    }

    /** 复刻 chelaile-mcp parseEncryptedEnvelope 的首个 {...} 截取（花括号配对，忽略字符串内/转义的引号）。 */
    internal fun extractFirstJson(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            when {
                inString -> when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                c == '"' -> inString = true
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, i + 1)
                }
            }
        }
        return null
    }

    internal fun mapDetail(d: BusDetailData): LineRealtime {
        val target = d.targetOrder
        // 已过站与仍在途两张表互斥：过站车只记 busId（无 ETA），供按车关注区分「已过站」与「查不到」。
        val (passedBuses, approaching) = d.buses.partition { target != null && isPassed(it, target) }
        val passed = passedBuses.mapNotNull { it.id }.distinct()
        // 每辆驶向该站的车取 travels[0]（travelTime>=0），按 travelTime 升序——首辆即最近一班。
        val etas = approaching.mapNotNull { b -> b.travels.firstOrNull()?.let { leanEta(it, b, target) } }
            .sortedBy { it.travelTime }
        return LineRealtime(
            lineId = d.line?.lineId ?: "",
            lineName = d.line?.name ?: "",
            direction = d.line?.direction ?: 0,
            endStationName = d.line?.endSn ?: "",
            targetOrder = target ?: 0,
            realData = d.realData ?: false,
            etas = etas,
            passedBuses = passed,
        )
    }

    /**
     * 过站判定（线上实测 2026-12，36 条样本 0 反例：`order` = 车辆即将到达的下一站序，
     * `order ≤ targetOrder` ⟺ 有距离且有 ETA）：
     * `order > targetOrder` **且** `distanceToWaitStn == -1`（只认这一种哨兵，其它负值不猜）。距离或 `order` 缺失、
     * 取值不符均不判过站（宁可不判：误判会让按车关注漏响铃）。
     */
    internal fun isPassed(b: RawBus, targetOrder: Int): Boolean {
        val order = b.nextOrder ?: return false
        if (order <= targetOrder) return false
        return b.distanceMeters == -1
    }

    /** travels[0] → BusEta；travelTime 缺失或为负 → null（0 视为即将进站，保留）。 */
    private fun leanEta(t: RawTravel, b: RawBus, targetOrder: Int?): BusEta? {
        val tt = t.travelTime ?: return null
        if (tt < 0) return null
        val order = b.nextOrder
        // 站数 = targetOrder - order：`order` 是即将到达的下一站序（从 1 起），0 或负值是哨兵，不算站数
        val stopsAway = if (order != null && targetOrder != null && order > 0 && targetOrder > 0) {
            (targetOrder - order).takeIf { it >= 0 }
        } else {
            null
        }
        return BusEta(
            travelTime = tt,
            arrivalTime = t.arrivalTime ?: -1L,
            displayTime = t.recommTip,
            busId = b.id,
            stopsAway = stopsAway,
        )
    }
}

// ---------- 线 DTO（ignoreUnknownKeys，仅取所需字段） ----------

@Serializable
internal data class Jsonr(
    val code: Int? = null,
    /** 线上信封实际用字符串 status（"00"=成功）；旧抓包为 code=0。两者都接受。 */
    val status: String? = null,
    val data: JsonElement? = null,
)

@Serializable
internal data class BusDetailData(
    val buses: List<RawBus> = emptyList(),
    val line: RawLine? = null,
    val targetOrder: Int? = null,
    val realData: Boolean? = null,
    @SerialName("encryptResult") val encryptResult: String? = null,
)

@Serializable
internal data class RawLine(
    val lineId: String? = null,
    val name: String? = null,
    val direction: Int? = null,
    @SerialName("endSn") val endSn: String? = null,
)

@Serializable
internal data class RawBus(
    val busId: JsonElement? = null,
    /** 车辆即将到达的下一站序（从 1 起）；与 `targetOrder` 比较得出站数 / 是否已过站。 */
    val order: JsonElement? = null,
    /** 距候车站米数；已驶过候车站为 -1。 */
    @SerialName("distanceToWaitStn") val distanceToWaitStn: JsonElement? = null,
    val travels: List<RawTravel> = emptyList(),
) {
    /**
     * 三个辅助字段均为按车关注新增，改动前上游的同名字段被 `ignoreUnknownKeys` 忽略。这里按 [JsonElement] 接收、
     * 容错提取：类型不符（浮点距离、数字 busId 等）只让该字段缺失，不让整条线路查询失败。
     */
    val id: String? get() = busId.asTextOrNull()
    val nextOrder: Int? get() = order.asIntOrNull()
    val distanceMeters: Int? get() = distanceToWaitStn.asIntOrNull()
}

private fun JsonElement?.asTextOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf(String::isNotBlank)

/** 整数照常；上游把整数写成浮点（`3.0` / `-1.0`）也接受，带小数的（距离 `1200.5`）或非数字文本视为缺失。 */
private fun JsonElement?.asIntOrNull(): Int? {
    val p = (this as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: return null
    val raw = p.content
    raw.toIntOrNull()?.let { return it }
    val d = raw.toDoubleOrNull() ?: return null
    return if (d.isFinite() && d == floor(d) && abs(d) <= Int.MAX_VALUE.toDouble()) d.toInt() else null
}

@Serializable
internal data class RawTravel(
    val travelTime: Int? = null,
    val arrivalTime: Long? = null,
    val recommTip: String? = null,
)
