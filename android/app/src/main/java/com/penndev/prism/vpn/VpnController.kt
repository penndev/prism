package com.penndev.prism.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.penndev.prism.data.RuleDraft
import com.penndev.prism.data.ServerItem
import com.penndev.prism.data.TrafficUi
import com.penndev.prism.data.formatBytes
import com.penndev.prism.engine.Engine
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object VpnController {
    const val ACTION_START = "com.penndev.prism.vpn.START"
    const val ACTION_STOP = "com.penndev.prism.vpn.STOP"

    // 用 SharedFlow 而不是 StateFlow：Service 的所有启动失败分支和重复停止分支
    // 都是在 _running 已经是 false 的情况下再写一次 false，StateFlow 会去重、
    // 不发射，于是 UI 侧的 vpnBusy 永远复位不了，开关卡死。
    // replay = 1 保留「当前状态」语义，晚订阅的收集者仍能拿到最后一次的值。
    private val _running = MutableSharedFlow<Boolean>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val running: SharedFlow<Boolean> = _running.asSharedFlow()

    private val _status = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val status: SharedFlow<String> = _status.asSharedFlow()

    private val _connections = MutableSharedFlow<String>(extraBufferCapacity = 256)
    val connections: SharedFlow<String> = _connections.asSharedFlow()

    private val _dns = MutableSharedFlow<String>(extraBufferCapacity = 256)
    val dns: SharedFlow<String> = _dns.asSharedFlow()

    val uploadBytes = AtomicLong(0)
    val downloadBytes = AtomicLong(0)

    @Volatile
    var session: ServerItem? = null
        private set

    // 域名 → Engine.RouteXxx。规则行是 "域名[,DIRECT|REJECT|PROXY]"，动作缺省或写错都按代理。
    @Volatile
    private var domainRoutes: Map<String, Long> = emptyMap()

    // IP 段规则。网段按掩码规整后做 key，查询时按出现过的掩码长度从长到短各查一次，
    // 耗时只和掩码长度种类有关、和规则条数无关，且更具体的网段优先。
    private class IpTable(val routes: Map<String, Long>, val bits: List<Int>)

    @Volatile
    private var ipTable = IpTable(emptyMap(), emptyList())

    @Volatile
    var rules: RuleDraft = RuleDraft()
        set(value) {
            field = value
            domainRoutes = value.domains.mapNotNull { line ->
                val domain = line.substringBefore(',').trim()
                if (!android.util.Patterns.DOMAIN_NAME.matcher(domain).matches()) return@mapNotNull null
                domain to parseAction(line)
            }.toMap()

            // 规则行是 "网段[,动作]"，不带掩码的单个 IP 按 /32 或 /128，解析不了的行忽略。
            val routes = HashMap<String, Long>()
            val bits = sortedSetOf<Int>(reverseOrder())
            for (line in value.ipRules) {
                val cidr = line.substringBefore(',').trim()
                val addr = parseIp(cidr.substringBefore('/')) ?: continue
                val n = if ('/' in cidr) cidr.substringAfter('/').toIntOrNull() ?: continue else addr.size * 8
                if (n !in 0..addr.size * 8) continue
                routes[ipKey(addr, n)] = parseAction(line)
                bits.add(n)
            }
            ipTable = IpTable(routes, bits.toList())
        }

    private fun parseAction(line: String): Long = when (line.substringAfter(',', "").trim().uppercase()) {
        "DIRECT" -> Engine.RouteDirect
        "REJECT" -> Engine.RouteReject
        else -> Engine.RouteProxy
    }

    private val IPV4 = Regex("""((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)""")
    private val HEX_GROUP = Regex("[0-9a-fA-F]{1,4}")

    /**
     * 只解析 IP 字面量，不是 IP 返回 null。IPv4 映射的 IPv6 地址按 IPv4 返回 4 字节。
     * 手写是因为 Android 的 InetAddress.getByName 解析不了就去查 DNS，
     * 而 InetAddresses.parseNumericAddress 要 API 29，minSdk 是 26。
     */
    fun parseIp(s: String): ByteArray? {
        if (IPV4.matches(s)) return s.split('.').map { it.toInt().toByte() }.toByteArray()
        val halves = s.split("::")
        if (':' !in s || halves.size > 2) return null
        val words = halves.map { half ->
            if (half.isEmpty()) return@map emptyList()
            half.split(':').flatMap { g ->
                when {
                    HEX_GROUP.matches(g) -> listOf(g.toInt(16))
                    IPV4.matches(g) -> g.split('.').map { it.toInt() }.chunked(2) { (a, b) -> a shl 8 or b }
                    else -> return null
                }
            }
        }
        val head = words[0]
        val tail = words.getOrElse(1) { emptyList() }
        val gap = 8 - head.size - tail.size
        if (if (halves.size == 2) gap < 1 else gap != 0) return null
        val all = head + List(gap) { 0 } + tail
        if (all.subList(0, 5).all { it == 0 } && all[5] == 0xFFFF) {
            return ByteArray(4) { (all[6 + it / 2] shr (if (it % 2 == 0) 8 else 0)).toByte() }
        }
        return ByteArray(16) { (all[it / 2] shr (if (it % 2 == 0) 8 else 0)).toByte() }
    }

    // 地址按掩码清零后，定长字节按 ISO-8859-1 一字节一字符转成字符串，拿来当 HashMap 的 key。
    private fun ipKey(addr: ByteArray, bits: Int): String {
        val masked = ByteArray(addr.size) { i ->
            val keep = (bits - i * 8).coerceIn(0, 8)
            (addr[i].toInt() and (0xFF shl (8 - keep))).toByte()
        }
        return String(masked, Charsets.ISO_8859_1) + "/" + bits
    }

    /** 查 IP 段规则，host 不是 IP（是域名）时返回 null。 */
    fun matchIp(host: String): Long? {
        val addr = parseIp(host) ?: return null
        val table = ipTable
        for (n in table.bits) {
            if (n > addr.size * 8) continue
            table.routes[ipKey(addr, n)]?.let { return it }
        }
        return null
    }

    /** 按域名自身、再逐级父域查规则表，没命中返回 null。 */
    fun matchDomain(name: String): Long? {
        val routes = domainRoutes
        var n = name.trim('.').lowercase()
        while (n.isNotEmpty()) {
            routes[n]?.let { return it }
            val i = n.indexOf('.')
            if (i < 0) return null
            n = n.substring(i + 1)
        }
        return null
    }

    @Volatile
    private var lastUp = 0L

    @Volatile
    private var lastDown = 0L

    fun start(context: Context, server: ServerItem) {
        session = server
        val intent = Intent(context, PrismVpnService::class.java).setAction(ACTION_START)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        context.startService(Intent(context, PrismVpnService::class.java).setAction(ACTION_STOP))
    }

    fun markRunning(value: Boolean) {
        _running.tryEmit(value)
        if (!value) {
            lastUp = 0
            lastDown = 0
        }
    }

    fun emitStatus(line: String) {
        _status.tryEmit(line)
    }

    fun emitConnection(line: String) {
        _connections.tryEmit(line)
    }

    fun emitDns(line: String) {
        _dns.tryEmit(line)
    }

    fun trafficUi(): TrafficUi {
        val up = uploadBytes.get()
        val down = downloadBytes.get()
        val upSpeed = (up - lastUp).coerceAtLeast(0)
        val downSpeed = (down - lastDown).coerceAtLeast(0)
        lastUp = up
        lastDown = down
        return TrafficUi(
            downSpeed = formatRate(downSpeed),
            upSpeed = formatRate(upSpeed),
            downTotal = formatBytes(down),
            upTotal = formatBytes(up),
        )
    }

    private fun formatRate(bytes: Long): String = "${formatBytes(bytes)}/s"
}
