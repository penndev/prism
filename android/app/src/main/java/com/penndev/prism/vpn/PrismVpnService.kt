package com.penndev.prism.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.penndev.prism.MainActivity
import com.penndev.prism.R
import com.penndev.prism.data.GEO_BYPASS
import com.penndev.prism.data.GEO_LOCAL
import com.penndev.prism.data.GEO_SELECTED
import com.penndev.prism.data.ipregionLookupIds
import com.penndev.prism.engine.Engine
import com.penndev.prism.engine.Handler
import com.penndev.prism.engine.Options
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PrismVpnService : VpnService() {
    private val running = AtomicBoolean(false)

    // Engine.start / Engine.stop 都是阻塞调用（stop 要等 gVisor 的 dispatch goroutine 退出），
    // establish() 同样可能耗时，放在主线程会 ANR。
    // 单线程执行器顺带保证启动和停止不会交错。
    private val worker = Executors.newSingleThreadExecutor()

    // 底层物理网络的 IPv4 DNS，作为 fakeip 的上游。VPN 开着时 activeNetwork 是我们自己的 VPN
    // （DNS 是 TUN_DNS），切换节点重启隧道时不能再读它，所以靠 networkCallback 跟踪底层网络。
    @Volatile
    private var upstream = ""

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            val dns = ipv4Dns(linkProperties)
            if (dns.isEmpty() || dns == upstream) return
            upstream = dns
            // 没在运行时也可以设，下次 Engine.start 会用同一个值
            Engine.setUpstream(dns)
            if (running.get()) VpnController.emitDns("Upstream DNS $dns")
        }
    }

    override fun onCreate() {
        super.onCreate()
        val cm = getSystemService(ConnectivityManager::class.java)
        // 服务在隧道起来之前创建，这时 activeNetwork 还是物理网络
        upstream = ipv4Dns(cm.getLinkProperties(cm.activeNetwork))
        // requestNetwork 跟踪系统选中的最佳非 VPN 网络，Wi-Fi 和蜂窝切换时会回调新网络。
        // registerDefaultNetworkCallback 对 VPN 应用自己返回的是 VPN，不能用。
        cm.requestNetwork(
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build(),
            networkCallback,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            VpnController.ACTION_STOP -> worker.execute { stopTunnel() }
            else -> {
                // startForegroundService 之后必须尽快进前台，不能排队等工作线程
                startAsForeground()
                worker.execute { startTunnel() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        worker.execute { stopTunnel() }
        worker.shutdown()
        // 给收尾留点时间，但不能无限占着主线程
        runCatching { worker.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS) }
        super.onDestroy()
    }

    override fun onRevoke() {
        worker.execute { stopTunnel() }
        super.onRevoke()
    }

    private fun startTunnel() {
        if (running.getAndSet(false)) {
            // 切换节点时服务已在跑。先停掉旧隧道，再用当前 session 重新建立。
            runCatching { Engine.stop() }
        }

        val server = VpnController.session
        if (server == null) {
            VpnController.emitStatus("Select a node before starting")
            VpnController.markRunning(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val builder = Builder()
            .setSession(getString(R.string.app_title))
            .setMtu(MTU)
            .addAddress(TUN_IPV4, 32)
            .addRoute("0.0.0.0", 0)
            .addAddress(TUN_IPV6, 128)
            .addRoute("::", 0)
            .addDnsServer(TUN_DNS)
            .setBlocking(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }
        val pfd = builder.establish()
        if (pfd == null) {
            VpnController.emitStatus("Could not create the VPN interface")
            VpnController.markRunning(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        // detachFd 之后这个 fd 归 Go 侧所有，由 Engine.stop() 负责关闭；
        // pfd 本身已经不持有它了，不用也不能再 close。
        val fd = pfd.detachFd()
        VpnController.uploadBytes.set(0)
        VpnController.downloadBytes.set(0)
        try {
            val opt = Options()
            opt.setFD(fd)
            opt.setMTU(MTU)
            opt.proxy = server.toProxyURL()
            opt.upstream = upstream
            opt.handler = VpnHandler()
            Engine.start(opt)
        } catch (error: Exception) {
            runCatching { ParcelFileDescriptor.adoptFd(fd).close() }
            VpnController.emitStatus("engine start: ${error.message}")
            VpnController.markRunning(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        running.set(true)
        VpnController.markRunning(true)
        VpnController.emitStatus("Local VPN connected")
        VpnController.emitDns("Upstream DNS ${upstream.ifBlank { "8.8.8.8" }}")
    }

    private fun stopTunnel() {
        if (!running.getAndSet(false)) {
            VpnController.markRunning(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        runCatching { Engine.stop() }
        VpnController.markRunning(false)
        VpnController.emitStatus("Stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startAsForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.vpn_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val launch = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setContentIntent(launch)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    // IP 库没打开时查不到地区，两种选中模式都走代理。库在 PrismApplication 里由后台线程打开，刚启动时可能还没好。
    private fun geoDirect(address: String): Boolean {
        val rules = VpnController.rules
        return when (rules.geoMode) {
            GEO_LOCAL -> true
            GEO_BYPASS -> Engine.ipregionStatus() != null && inSelectedAreas(address, rules.selectedAreaIds)
            GEO_SELECTED -> Engine.ipregionStatus() != null && !inSelectedAreas(address, rules.selectedAreaIds)
            else -> false
        }
    }

    private fun inSelectedAreas(address: String, ids: Set<Long>): Boolean {
        if (ids.isEmpty()) return false
        for (id in ipregionLookupIds(address)) {
            if (id in ids) return true
        }
        return false
    }

    private fun ipv4Dns(linkProperties: LinkProperties?): String {
        val servers = linkProperties?.dnsServers ?: return ""
        for (server in servers) {
            if (server.isLoopbackAddress || server.isAnyLocalAddress) continue
            val host = server.hostAddress ?: continue
            if (host.contains(':')) continue
            return host
        }
        return ""
    }

    private inner class VpnHandler : Handler {
        override fun protect(fd: Int): Boolean = this@PrismVpnService.protect(fd)

        override fun onStatus(line: String?) {
            val text = line.orEmpty()
            if (text.isNotEmpty()) VpnController.emitStatus(text)
        }

        override fun onConnection(network: String?, address: String?, err: String?) {
            VpnController.emitConnection("${network.orEmpty()} ${address.orEmpty()}: ${err.orEmpty()}")
        }

        override fun onDNS(name: String?, qtype: String?, result: String?) {
            val host = name.orEmpty()
            val kind = qtype.orEmpty()
            if (host.isEmpty() && kind.isEmpty()) return
            val answer = result.orEmpty()
            val line = if (answer.isEmpty()) "$host $kind" else "$host $kind $answer"
            VpnController.emitDns(line)
        }

        // 任何动作的域名都要回假 IP，Go 才能把连接换回域名交给 route。
        override fun needFake(name: String?): Boolean = VpnController.matchDomain(name.orEmpty()) != null

        // 依次看域名规则、IP 段规则，都没命中再按地域模式。目标是域名时 IP 段规则不会命中，不为此额外解析域名。
        override fun route(network: String?, address: String?): Long {
            val dest = address.orEmpty()
            val host = dest.substringBeforeLast(':').removeSurrounding("[", "]")
            val route = VpnController.matchDomain(host)
                ?: VpnController.matchIp(host)
                ?: if (geoDirect(dest)) Engine.RouteDirect else Engine.RouteProxy
            val tag = when (route) {
                Engine.RouteDirect -> "direct"
                Engine.RouteReject -> "reject"
                else -> "proxy"
            }
            VpnController.emitConnection("$tag ${network.orEmpty()} $dest")
            return route
        }

        override fun onProxyRead(n: Long) {
            if (n > 0) VpnController.uploadBytes.addAndGet(n)
        }

        override fun onProxyWrite(n: Long) {
            if (n > 0) VpnController.downloadBytes.addAndGet(n)
        }
    }

    companion object {
        private const val CHANNEL_ID = "prism_vpn"
        private const val NOTIFICATION_ID = 1
        private const val MTU = 1500
        private const val TUN_IPV4 = "172.19.0.1"
        private const val TUN_IPV6 = "fd19::1"

        // 只是告诉系统「隧道内的 DNS 服务器是这个地址」。
        // 实际上所有目标端口 53 的 UDP 都在 Go 侧被 fakeip 无条件劫持，不看目标 IP，
        // 真正的上游是底层物理网络的 DNS（见 upstream）。
        private const val TUN_DNS = "8.8.8.8"

        private const val SHUTDOWN_WAIT_MS = 2000L
    }
}
