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

    // 域名 → Engine.RouteXxx。规则行是 "域名或网段[,DIRECT|REJECT|PROXY]"，动作缺省或写错都按代理。
    @Volatile
    private var domainRoutes: Map<String, Long> = emptyMap()

    // IP 段规则。网段按掩码规整后做 key，查询时按出现过的掩码长度从长到短各查一次，
    // 耗时只和掩码长度种类有关、和规则条数无关，且更具体的网段优先。
    private class IpTable(val routes: Map<String, Long>, val bits: List<Int>)

    /** 解析好的一行规则：addr 不为空时是网段，否则是 domain。 */
    class RuleLine(val domain: String?, val addr: ByteArray?, val bits: Int, val action: Long)

    @Volatile
    private var ipTable = IpTable(emptyMap(), emptyList())

    @Volatile
    var rules: RuleDraft = RuleDraft()
        set(value) {
            // 规则可能有几万行。只改地域模式或勾选时 lines 是同一个对象，不用重建两张表。
            if (value.lines !== field.lines) {
                val domains = HashMap<String, Long>()
                val routes = HashMap<String, Long>()
                val bits = sortedSetOf<Int>(reverseOrder())
                for (line in value.lines) {
                    val r = parseRuleLine(line) ?: continue
                    if (r.addr != null) {
                        routes[ipKey(r.addr, r.bits)] = r.action
                        bits.add(r.bits)
                    } else if (r.domain != null) {
                        domains[r.domain] = r.action
                    }
                }
                domainRoutes = domains
                ipTable = IpTable(routes, bits.toList())
            }
            field = value
        }

    /**
     * 编辑页保存时整理规则。同一个域名或网段只留最后一行；子域名的最近上级、小网段的最近大网段
     * 动作相同时删掉，动作不同的是例外，保留。单个 IP 补上 /32 或 /128。注释和解析不了的行原样保留。
     */
    fun cleanRuleLines(lines: List<String>): List<String> {
        val parsed = lines.map { parseRuleLine(it) }
        val lastDomain = HashMap<String, Int>()
        val lastIp = HashMap<String, Int>()
        parsed.forEachIndexed { i, r ->
            when {
                r == null -> {}
                r.addr != null -> lastIp[ipKey(r.addr, r.bits)] = i
                r.domain != null -> lastDomain[r.domain] = i
            }
        }
        val out = ArrayList<String>(lines.size)
        for ((i, line) in lines.withIndex()) {
            val r = parsed[i]
            if (r == null) {
                out.add(line)
                continue
            }
            var parent: Int? = null
            if (r.addr != null) {
                if (lastIp[ipKey(r.addr, r.bits)] != i) continue
                var b = r.bits - 1
                while (parent == null && b >= 0) parent = lastIp[ipKey(r.addr, b--)]
            } else if (r.domain != null) {
                if (lastDomain[r.domain] != i) continue
                var d: String = r.domain
                while (parent == null && '.' in d) {
                    d = d.substringAfter('.')
                    parent = lastDomain[d]
                }
            }
            if (parent != null && parsed[parent]?.action == r.action) continue
            val head = line.substringBefore(',')
            out.add(if (r.addr != null && '/' !in head) "${head.trim()}/${r.bits}${line.substring(head.length)}" else line)
        }
        return out
    }

    /** 解析 "域名或网段[,动作]"，注释和解析不了的行返回 null。IP 优先，1.1.1.1 不当成域名。 */
    fun parseRuleLine(line: String): RuleLine? {
        val head = line.substringBefore(',').trim()
        val action = parseAction(line)
        val addr = parseIp(head.substringBefore('/').trim())
        if (addr != null) {
            val bits = if ('/' in head) head.substringAfter('/').trim().toIntOrNull() else addr.size * 8
            return if (bits != null && bits in 0..addr.size * 8) RuleLine(null, addr, bits, action) else null
        }
        val domain = head.trim('.').lowercase()
        if (!android.util.Patterns.DOMAIN_NAME.matcher(domain).matches()) return null
        return RuleLine(domain, null, 0, action)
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
