package com.penndev.prism.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.penndev.prism.PrismApplication
import com.penndev.prism.applyAppLanguage
import com.penndev.prism.R
import com.penndev.prism.data.AppSettings
import com.penndev.prism.data.GEO_BYPASS
import com.penndev.prism.data.GEO_GLOBAL
import com.penndev.prism.data.GEO_SELECTED
import com.penndev.prism.data.AreaUi
import com.penndev.prism.data.HOST_PATTERN
import com.penndev.prism.data.LatencyTestSettings
import com.penndev.prism.data.Prefs
import com.penndev.prism.data.RuleDraft
import com.penndev.prism.data.ServerItem
import com.penndev.prism.data.Subscription
import com.penndev.prism.data.SubscriptionException
import com.penndev.prism.data.SubscriptionParser
import com.penndev.prism.data.SystemSettings
import com.penndev.prism.data.TrafficUi
import com.penndev.prism.data.deleteIpregionDb
import com.penndev.prism.data.downloadIpregionDb
import com.penndev.prism.data.formatBytes
import com.penndev.prism.data.installIpregionDb
import com.penndev.prism.data.ipregionFile
import com.penndev.prism.data.ipregionStatus
import com.penndev.prism.data.loadAreaTree
import com.penndev.prism.engine.Engine
import com.penndev.prism.engine.PingCallback
import com.penndev.prism.vpn.VpnController
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LOG_LIMIT = 1000
private val logClock = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
internal const val PING_MANUAL = "manual"

data class PrismUiState(
    val settings: AppSettings = AppSettings(),
    val servers: List<ServerItem> = emptyList(),
    val subscriptions: List<Subscription> = emptyList(),
    val selectedId: String? = null,
    val running: Boolean = false,
    val vpnBusy: Boolean = false,
    val vpnDesired: Boolean = false,
    val pingingGroup: String? = null,
    val importing: Boolean = false,
    val importPreview: List<ServerItem> = emptyList(),
    val importSource: String? = null,
    val statusLogs: List<String> = emptyList(),
    val connectionLogs: List<String> = emptyList(),
    val dnsLogs: List<String> = emptyList(),
    val traffic: TrafficUi = TrafficUi(),
    val rules: RuleDraft = RuleDraft(),
    val geoAreas: List<AreaUi> = emptyList(),
    val dbStatus: String = "",
    val dbReady: Boolean = false,
    val dbBusy: Boolean = false,
    val snackbar: String? = null,
) {
    val selectedServer: ServerItem?
        get() = servers.firstOrNull { it.id == selectedId }
}

class PrismViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs: Prefs = (application as PrismApplication).prefs
    private val app get() = getApplication<Application>()

    private val _state = MutableStateFlow(PrismUiState())
    val state: StateFlow<PrismUiState> = _state.asStateFlow()

    init {
        val settings = prefs.loadSettings()
        val servers = prefs.loadServers()
        _state.value = PrismUiState(
            settings = settings,
            servers = servers,
            subscriptions = prefs.loadSubscriptions(),
            selectedId = prefs.loadSelectedId(),
            // PrismApplication 启动时已经从存储载入，不再读一遍、解析一遍。
            rules = VpnController.rules,
        )
        appendStatus("Loaded ${servers.size} nodes")
        observeVpn()
        viewModelScope.launch(Dispatchers.IO) { refreshEngineUi() }
    }

    fun consumeSnackbar() {
        _state.update { it.copy(snackbar = null) }
    }

    fun snack(message: String) {
        _state.update { it.copy(snackbar = message) }
    }

    fun snack(resId: Int, vararg args: Any) {
        snack(str(resId, *args))
    }

    fun selectServer(server: ServerItem?) {
        val previous = _state.value.selectedId
        _state.update { it.copy(selectedId = server?.id) }
        prefs.saveSelectedId(server?.id)
        if (server == null) {
            if (_state.value.running) stop()
            appendStatus("Current node cleared")
            return
        }
        appendStatus("Selected ${server.displayName}")
        if (server.id != previous && _state.value.running) {
            VpnController.start(app, server)
            appendStatus("Starting VPN (${server.displayName})")
        }
    }

    fun start() {
        if (_state.value.vpnBusy) return
        val server = _state.value.selectedServer
        if (server == null) {
            snack(str(R.string.proxy_need_node))
            return
        }
        _state.update { it.copy(vpnBusy = true, vpnDesired = true) }
        VpnController.start(app, server)
        appendStatus("Starting VPN (${server.displayName})")
    }

    fun stop() {
        _state.update { it.copy(vpnBusy = true, vpnDesired = false) }
        VpnController.stop(app)
    }

    fun onVpnPermissionDenied() {
        _state.update {
            it.copy(
                vpnBusy = false,
                vpnDesired = false,
                snackbar = str(R.string.vpn_permission_denied),
            )
        }
    }

    fun pingGroup(subscriptionId: String?) {
        val targets = _state.value.servers.filter { it.subscriptionId == subscriptionId }
        pingTargets(if (subscriptionId == null) PING_MANUAL else subscriptionId, targets, subscriptionId)
    }

    fun pingServer(id: String) {
        val server = _state.value.servers.firstOrNull { it.id == id } ?: return
        pingTargets("server:$id", listOf(server), server.subscriptionId)
    }

    private fun pingTargets(key: String, targets: List<ServerItem>, subscriptionId: String?) {
        val host = _state.value.settings.latencyTest.host.trim()
        if (host.isEmpty()) {
            snack(str(R.string.settings_latency_test_host_required))
            return
        }
        if (targets.isEmpty() || _state.value.pingingGroup != null) return
        val sortAfter = _state.value.settings.latencyTest.sortAfterPing
        _state.update { it.copy(pingingGroup = key) }
        val finished = AtomicInteger(0)
        val total = targets.size
        for (server in targets) {
            Engine.pingAsync(server.toProxyURL(), host, PingCallback { ms ->
                _state.update { state ->
                    state.copy(
                        servers = state.servers.map {
                            if (it.id == server.id) it.copy(latencyMs = ms.toInt()) else it
                        },
                    )
                }
                if (finished.incrementAndGet() == total) {
                    val latest = _state.value.servers
                    val next = if (sortAfter) {
                        // 只排这一组，避免一次测速打乱其他订阅的节点顺序。
                        val cmp = latencyComparator()
                        val indexes = latest.indices.filter { latest[it].subscriptionId == subscriptionId }
                        val sorted = indexes.map { latest[it] }.sortedWith(cmp)
                        latest.toMutableList().also { list ->
                            indexes.forEachIndexed { offset, index -> list[index] = sorted[offset] }
                        }
                    } else {
                        latest
                    }
                    prefs.saveServers(next)
                    _state.update { it.copy(servers = next, pingingGroup = null) }
                }
            })
        }
    }

    fun parseSubscription(type: String, source: String) {
        val trimmed = source.trim()
        if (trimmed.isEmpty()) {
            snack(str(R.string.subscribe_error_url))
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            runCatching {
                withContext(Dispatchers.IO) {
                    val isUrl = trimmed.startsWith("http://", ignoreCase = true) ||
                        trimmed.startsWith("https://", ignoreCase = true)
                    if (isUrl) fetchSubscription(type, trimmed)
                    else SubscriptionParser.parseContent(type, trimmed)
                }
            }.onSuccess { servers ->
                _state.update {
                    it.copy(
                        importing = false,
                        importPreview = servers,
                        importSource = str(R.string.subscribe_source_url),
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        importing = false,
                        importPreview = emptyList(),
                        importSource = null,
                        snackbar = errorMessage(error),
                    )
                }
            }
        }
    }

    fun updateSubscriptionInfo(id: String, type: String, url: String, remark: String) {
        val list = _state.value.subscriptions
        val index = list.indexOfFirst { it.id == id }
        if (index < 0) return
        val next = list.toMutableList()
        next[index] = Subscription(id = id, type = type.trim(), url = url.trim(), remark = remark.trim())
        prefs.saveSubscriptions(next)
        _state.update { it.copy(subscriptions = next, snackbar = str(R.string.subscribe_saved)) }
    }

    fun confirmImport(id: String?, type: String, url: String, remark: String) {
        val preview = _state.value.importPreview
        if (preview.isEmpty()) {
            snack(str(R.string.subscribe_error_no_preview))
            return
        }
        saveSubscriptionNodes(
            Subscription(
                id = id ?: UUID.randomUUID().toString(),
                type = type.trim(),
                url = url.trim(),
                remark = remark.trim(),
            ),
            preview,
        )
    }

    fun refreshSubscription(id: String) {
        val sub = _state.value.subscriptions.firstOrNull { it.id == id } ?: return
        val source = sub.url.trim()
        if (source.isEmpty() || _state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            runCatching {
                withContext(Dispatchers.IO) {
                    val isUrl = source.startsWith("http://", ignoreCase = true) ||
                        source.startsWith("https://", ignoreCase = true)
                    if (isUrl) fetchSubscription(sub.type, source)
                    else SubscriptionParser.parseContent(sub.type, source)
                }
            }.onSuccess { servers ->
                saveSubscriptionNodes(sub, servers)
            }.onFailure { error ->
                _state.update { it.copy(importing = false, snackbar = errorMessage(error)) }
            }
        }
    }

    fun deleteSubscription(id: String) {
        val selectedInSub = _state.value.selectedServer?.subscriptionId == id
        val remain = _state.value.servers.filter { it.subscriptionId != id }
        val subs = _state.value.subscriptions.filter { it.id != id }
        prefs.saveSubscriptions(subs)
        prefs.saveServers(remain)
        _state.update {
            it.copy(
                servers = remain,
                subscriptions = subs,
                importPreview = emptyList(),
                importSource = null,
            )
        }
        if (selectedInSub) selectServer(null)
    }

    private fun saveSubscriptionNodes(subscription: Subscription, preview: List<ServerItem>) {
        val tagged = preview.map { it.copy(subscriptionId = subscription.id) }
        // 只换掉这条订阅的节点，手动节点和其他订阅留着。
        val merged = _state.value.servers.filter { it.subscriptionId != subscription.id } + tagged
        val subs = _state.value.subscriptions.toMutableList()
        val index = subs.indexOfFirst { it.id == subscription.id }
        if (index >= 0) subs[index] = subscription else subs += subscription
        val selectedStill = merged.firstOrNull { it.id == _state.value.selectedId }
        val shouldStop = selectedStill == null && _state.value.running
        prefs.saveSubscriptions(subs)
        prefs.saveServers(merged)
        prefs.saveSelectedId(selectedStill?.id)
        if (shouldStop) stop()
        _state.update {
            it.copy(
                servers = merged,
                subscriptions = subs,
                selectedId = selectedStill?.id,
                importing = false,
                importPreview = emptyList(),
                importSource = null,
                snackbar = str(R.string.subscribe_imported, preview.size),
            )
        }
        appendStatus("Imported ${preview.size} nodes")
    }

    fun importManualNodes(raw: String, onAdded: () -> Unit) {
        val text = raw.trim()
        if (text.isEmpty()) {
            snack(str(R.string.subscribe_error_empty))
            return
        }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (text.startsWith("{")) listOf(SubscriptionParser.parseOne(text))
                    else SubscriptionParser.parseContent("prism", text)
                }
            }.onSuccess { incoming ->
                val current = _state.value.servers.toMutableList()
                var added = 0
                incoming.forEach { node ->
                    val id = SubscriptionParser.identity(node.host, node.protocol, node.username, node.password)
                    val exists = current.any {
                        SubscriptionParser.identity(it.host, it.protocol, it.username, it.password) == id
                    }
                    if (exists) return@forEach
                    current += node.copy(id = id, subscriptionId = null)
                    added++
                }
                if (added == 0) {
                    snack(str(R.string.server_list_duplicate))
                    return@onSuccess
                }
                prefs.saveServers(current)
                _state.update {
                    it.copy(servers = current, snackbar = str(R.string.server_list_imported, added))
                }
                onAdded()
            }.onFailure { error ->
                snack(errorMessage(error))
            }
        }
    }

    fun addOrUpdateServer(
        editingId: String?,
        host: String,
        remark: String,
        protocol: String,
        username: String,
        password: String,
    ): Boolean {
        val trimmedHost = host.trim()
        if (trimmedHost.isEmpty()) {
            snack(str(R.string.server_list_validate_host))
            return false
        }
        if (!HOST_PATTERN.matches(trimmedHost)) {
            snack(str(R.string.server_list_validate_host_format))
            return false
        }
        if (protocol.isBlank()) {
            snack(str(R.string.server_list_validate_protocol))
            return false
        }
        val current = _state.value.servers.toMutableList()
        val payload = ServerItem(
            id = editingId ?: UUID.randomUUID().toString(),
            host = trimmedHost,
            remark = remark.trim(),
            protocol = protocol,
            username = username.trim(),
            password = password,
            subscriptionId = editingId?.let { id ->
                current.firstOrNull { it.id == id }?.subscriptionId
            },
        )
        val nextId = SubscriptionParser.identity(
            payload.host, payload.protocol, payload.username, payload.password,
        )
        if (current.any {
                it.id != payload.id &&
                    SubscriptionParser.identity(it.host, it.protocol, it.username, it.password) == nextId
            }
        ) {
            snack(str(R.string.server_list_duplicate))
            return false
        }
        val idx = current.indexOfFirst { it.id == payload.id }
        val message: String
        if (idx >= 0) {
            current[idx] = payload.copy(latencyMs = current[idx].latencyMs)
            message = str(R.string.server_list_update_success)
        } else {
            current += payload
            message = str(R.string.server_list_add_success)
        }
        prefs.saveServers(current)
        _state.update { it.copy(servers = current, snackbar = message) }
        if (editingId != null && _state.value.selectedId == editingId) {
            selectServer(current.first { it.id == payload.id })
        }
        return true
    }

    fun deleteServer(id: String) {
        val remain = _state.value.servers.filterNot { it.id == id }
        prefs.saveServers(remain)
        if (_state.value.selectedId == id) selectServer(null)
        _state.update { it.copy(servers = remain, snackbar = str(R.string.server_list_delete_success)) }
    }

    fun deleteServers(ids: Set<String>) {
        val remain = _state.value.servers.filterNot { it.id in ids }
        prefs.saveServers(remain)
        if (_state.value.selectedId in ids) selectServer(null)
        _state.update { it.copy(servers = remain, snackbar = str(R.string.server_list_delete_success)) }
    }

    fun updateLatencySettings(transform: (LatencyTestSettings) -> LatencyTestSettings) {
        updateSettings { it.copy(latencyTest = transform(it.latencyTest)) }
    }

    fun updateSystemSettings(transform: (SystemSettings) -> SystemSettings) {
        val previous = _state.value.settings.system
        updateSettings { it.copy(system = transform(it.system)) }
        val next = _state.value.settings.system
        if (previous.language != next.language) applyAppLanguage(next.language)
    }

    fun clearStatusLogs() {
        _state.update { it.copy(statusLogs = emptyList()) }
    }

    fun clearConnectionLogs() {
        _state.update { it.copy(connectionLogs = emptyList()) }
    }

    fun clearDnsLogs() {
        _state.update { it.copy(dnsLogs = emptyList()) }
    }

    // 规则行可能有几万行，落库和重建匹配表放到后台。单线程按提交顺序执行，最后生效的总是最新一次修改。
    private val rulesWriter = Dispatchers.Default.limitedParallelism(1)

    fun updateRules(transform: (RuleDraft) -> RuleDraft) {
        val old = _state.value.rules
        val rules = transform(old)
        _state.update { it.copy(rules = rules) }
        viewModelScope.launch(rulesWriter) {
            prefs.saveRules(rules)
            if (rules.lines !== old.lines) prefs.saveRuleLines(rules.lines)
            VpnController.rules = rules
        }
    }

    /** text 按行追加到规则末尾再整理，同一域名或网段以后加的为准。 */
    fun addRules(text: String) {
        val base = _state.value.rules.lines
        viewModelScope.launch {
            val cleaned = withContext(Dispatchers.Default) {
                VpnController.cleanRuleLines(base + text.lines().map { it.trim() }.filter { it.isNotEmpty() })
            }
            updateRules { it.copy(lines = cleaned) }
        }
    }

    fun deleteDb() {
        runDbJob(R.string.rules_db_deleted) {
            try {
                deleteIpregionDb(ipregionFile(app))
            } catch (_: IllegalStateException) {
                error(str(R.string.rules_db_delete_failed))
            }
        }
    }

    fun downloadDb() {
        val url = _state.value.rules.dbUrl.trim()
        if (url.isEmpty()) {
            snack(str(R.string.rules_db_url_required))
            return
        }
        runDbJob(R.string.rules_download_ok) {
            val dest = ipregionFile(app)
            val tmp = File(app.cacheDir, "ipregion-download.tmp")
            downloadIpregionDb(url, dest, tmp)
        }
    }

    fun importDb(uri: Uri) {
        runDbJob(R.string.rules_upload_ok) {
            val tmp = File(app.cacheDir, "ipregion-upload.tmp")
            app.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            } ?: error(str(R.string.rules_upload_empty))
            installIpregionDb(tmp, ipregionFile(app))
            tmp.delete()
        }
    }

    private fun observeVpn() {
        viewModelScope.launch {
            VpnController.running.collect { running ->
                _state.update {
                    it.copy(running = running, vpnBusy = false, vpnDesired = running)
                }
            }
        }
        viewModelScope.launch {
            VpnController.status.collect { line -> appendStatus(line) }
        }
        viewModelScope.launch {
            VpnController.connections.collect { line ->
                if (_state.value.settings.system.enableLogRecording) {
                    _state.update { it.copy(connectionLogs = (it.connectionLogs + stamp(line)).takeLast(LOG_LIMIT)) }
                }
            }
        }
        viewModelScope.launch {
            VpnController.dns.collect { line ->
                if (_state.value.settings.system.enableLogRecording) {
                    _state.update { it.copy(dnsLogs = (it.dnsLogs + stamp(line)).takeLast(LOG_LIMIT)) }
                }
            }
        }
        viewModelScope.launch {
            while (true) {
                delay(1_000)
                if (_state.value.running) {
                    _state.update { it.copy(traffic = VpnController.trafficUi()) }
                }
            }
        }
    }

    private fun runDbJob(okRes: Int, block: () -> Unit) {
        if (_state.value.dbBusy) return
        viewModelScope.launch {
            _state.update { it.copy(dbBusy = true) }
            val error = withContext(Dispatchers.IO) {
                runCatching { block() }.exceptionOrNull()
            }
            if (error == null) {
                updateRules {
                    val mode = if (it.geoMode == GEO_BYPASS || it.geoMode == GEO_SELECTED) GEO_GLOBAL else it.geoMode
                    it.copy(selectedAreaIds = emptySet(), geoMode = mode)
                }
            }
            withContext(Dispatchers.IO) { refreshEngineUi() }
            _state.update {
                it.copy(
                    dbBusy = false,
                    snackbar = error?.message?.takeIf { msg -> msg.isNotBlank() } ?: str(okRes),
                )
            }
        }
    }

    private fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value.settings)
        prefs.saveSettings(next)
        _state.update { it.copy(settings = next) }
    }

    private fun appendStatus(line: String) {
        _state.update { it.copy(statusLogs = (it.statusLogs + stamp(line)).takeLast(LOG_LIMIT)) }
    }

    private fun stamp(line: String): String {
        val time = java.time.LocalTime.now().format(logClock)
        val singleLine = line.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        return "$time $singleLine"
    }

    private fun refreshEngineUi() {
        val st = ipregionStatus()
        val ready = st.exists
        val text = if (!ready) {
            str(R.string.rules_db_missing)
        } else {
            val ver = st.version.ifBlank { "-" }
            str(R.string.rules_db_status, ver, formatBytes(st.size), st.areas)
        }
        val areas = if (ready) loadAreaTree() else emptyList()
        _state.update { it.copy(dbStatus = text, dbReady = ready, geoAreas = areas) }
    }

    private fun fetchSubscription(type: String, url: String): List<ServerItem> {
        val userAgent = when {
            type.equals("shadowrocket", ignoreCase = true) -> "shadowrocket/*"
            type.equals("prism", ignoreCase = true) -> {
                val version = runCatching {
                    @Suppress("DEPRECATION")
                    app.packageManager.getPackageInfo(app.packageName, 0).versionName
                }.getOrNull().orEmpty().trim()
                if (version.isEmpty()) "prism/*" else "prism/$version"
            }
            else -> null
        }
        val body = try {
            httpGet(url, userAgent)
        } catch (error: SubscriptionException) {
            throw error
        } catch (_: Exception) {
            throw SubscriptionException(R.string.subscribe_error_fetch)
        }
        return SubscriptionParser.parseContent(type, body)
    }

    private fun httpGet(url: String, userAgent: String?): String {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") {
            throw SubscriptionException(R.string.subscribe_error_fetch)
        }
        val connection = (uri.toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            instanceFollowRedirects = true
            if (!userAgent.isNullOrBlank()) {
                setRequestProperty("User-Agent", userAgent)
            }
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (body.length > 2 * 1024 * 1024) {
                throw SubscriptionException(R.string.subscribe_error_fetch)
            }
            if (code !in 200..299) {
                throw SubscriptionException(R.string.subscribe_error_http, code)
            }
            if (body.isBlank()) {
                throw SubscriptionException(R.string.subscribe_error_empty)
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun str(resId: Int, vararg args: Any): String = app.getString(resId, *args)

    private fun errorMessage(error: Throwable): String {
        return if (error is SubscriptionException) {
            str(error.messageRes, *error.formatArgs)
        } else {
            error.message?.takeIf { it.isNotBlank() } ?: str(R.string.subscribe_error_unknown)
        }
    }

    private fun latencyComparator(): Comparator<ServerItem> = Comparator { a, b ->
        fun rank(item: ServerItem): Pair<Int, Int> {
            val latency = item.latencyMs
            return when {
                latency == null -> 2 to Int.MAX_VALUE
                latency < 0 -> 1 to Int.MAX_VALUE
                else -> 0 to latency
            }
        }
        val ra = rank(a)
        val rb = rank(b)
        if (ra.first != rb.first) ra.first - rb.first else ra.second - rb.second
    }
}
