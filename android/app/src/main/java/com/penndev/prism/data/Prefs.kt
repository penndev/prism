package com.penndev.prism.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class Prefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("prism", Context.MODE_PRIVATE)

    fun loadSettings(): AppSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return AppSettings()
        return runCatching {
            val obj = JSONObject(raw)
            val latency = obj.optJSONObject("latencyTest")
            val system = obj.optJSONObject("system")
            AppSettings(
                latencyTest = LatencyTestSettings(
                    host = latency?.optString("host") ?: "google.com",
                    sortAfterPing = latency?.optBoolean("sortAfterPing", true) ?: true,
                ),
                system = SystemSettings(
                    language = system?.optString("language").orEmpty().ifBlank { LANGUAGE_SYSTEM },
                    themeMode = runCatching {
                        ThemeMode.valueOf(system?.optString("themeMode") ?: "System")
                    }.getOrDefault(ThemeMode.System),
                    enableLogRecording = system?.optBoolean("enableLogRecording", true) ?: true,
                ),
            )
        }.getOrDefault(AppSettings())
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putString(
                KEY_SETTINGS,
                JSONObject()
                    .put(
                        "latencyTest",
                        JSONObject()
                            .put("host", settings.latencyTest.host)
                            .put("sortAfterPing", settings.latencyTest.sortAfterPing),
                    )
                    .put(
                        "system",
                        JSONObject()
                            .put("language", settings.system.language)
                            .put("themeMode", settings.system.themeMode.name)
                            .put("enableLogRecording", settings.system.enableLogRecording),
                    )
                    .toString(),
            )
            .apply()
    }

    fun loadServers(): List<ServerItem> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val host = obj.optString("host")
                    val protocol = SubscriptionParser.normalizeProtocol(obj.optString("protocol", "socks5"))
                    val username = obj.optString("username")
                    val password = obj.optString("password")
                    val storedId = obj.optString("id")
                    add(
                        ServerItem(
                            id = storedId.ifBlank {
                                SubscriptionParser.identity(host, protocol, username, password)
                            },
                            host = host,
                            remark = obj.optString("remark"),
                            username = username,
                            password = password,
                            protocol = protocol,
                            latencyMs = if (obj.isNull("latencyMs")) null else obj.optInt("latencyMs"),
                            subscriptionId = if (obj.isNull("subscriptionId")) {
                                null
                            } else {
                                obj.optString("subscriptionId").ifBlank { null }
                            },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveServers(servers: List<ServerItem>) {
        val arr = JSONArray()
        servers.forEach { server ->
            arr.put(
                JSONObject()
                    .put("id", server.id)
                    .put("host", server.host)
                    .put("remark", server.remark)
                    .put("username", server.username)
                    .put("password", server.password)
                    .put("protocol", server.protocol)
                    .put("latencyMs", server.latencyMs ?: JSONObject.NULL)
                    .put("subscriptionId", server.subscriptionId ?: JSONObject.NULL),
            )
        }
        prefs.edit().putString(KEY_SERVERS, arr.toString()).apply()
    }

    fun loadSubscriptions(): List<Subscription> {
        fun usable(obj: JSONObject?): Subscription? {
            if (obj == null) return null
            val type = obj.optString("type")
            val url = obj.optString("url")
            if (type.isBlank() && url.isBlank()) return null
            return Subscription(
                id = obj.optString("id").ifBlank { Subscription.ID },
                type = type,
                url = url,
                remark = obj.optString("remark"),
            )
        }
        prefs.getString(KEY_SUBSCRIPTIONS, null)?.let { raw ->
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        usable(arr.optJSONObject(i))?.let { add(it) }
                    }
                }
            }.getOrDefault(emptyList())
        }
        // 旧版只在 subscription 里存一条。收进列表后删掉旧键，避免下次启动又当成唯一订阅导回来。
        val old = prefs.getString(KEY_SUBSCRIPTION, null) ?: return emptyList()
        val one = runCatching { usable(JSONObject(old)) }.getOrNull() ?: return emptyList()
        val list = listOf(one)
        saveSubscriptions(list)
        return list
    }

    fun saveSubscriptions(list: List<Subscription>) {
        val arr = JSONArray()
        list.forEach { sub ->
            arr.put(
                JSONObject()
                    .put("id", sub.id)
                    .put("type", sub.type)
                    .put("url", sub.url)
                    .put("remark", sub.remark),
            )
        }
        prefs.edit()
            .putString(KEY_SUBSCRIPTIONS, arr.toString())
            .remove(KEY_SUBSCRIPTION)
            .apply()
    }

    fun loadSelectedId(): String? = prefs.getString(KEY_SELECTED, null)

    fun saveSelectedId(id: String?) {
        prefs.edit().putString(KEY_SELECTED, id).apply()
    }

    fun loadRules(): RuleDraft {
        val raw = prefs.getString(KEY_RULES, null) ?: return RuleDraft()
        return runCatching {
            val obj = JSONObject(raw)
            val areas = obj.optJSONArray("selectedAreaIds")
            val domainsArr = obj.optJSONArray("domains")
            val ipArr = obj.optJSONArray("ipRules")
            RuleDraft(
                selectedAreaIds = buildSet {
                    if (areas != null) {
                        for (i in 0 until areas.length()) {
                            val id = areas.optLong(i, 0L)
                            if (id > 0L) add(id)
                        }
                    }
                },
                dbUrl = obj.optString("dbUrl"),
                domains = buildList {
                    if (domainsArr != null) {
                        for (i in 0 until domainsArr.length()) {
                            val d = domainsArr.optString(i).trim().trim('.').lowercase()
                            if (d.isNotEmpty()) add(d)
                        }
                    }
                },
                ipRules = buildList {
                    if (ipArr != null) {
                        for (i in 0 until ipArr.length()) {
                            val line = ipArr.optString(i).trim()
                            if (line.isNotEmpty()) add(line)
                        }
                    }
                },
            )
        }.getOrDefault(RuleDraft())
    }

    fun saveRules(draft: RuleDraft) {
        val areas = JSONArray()
        draft.selectedAreaIds.forEach { areas.put(it) }
        val domains = JSONArray()
        draft.domains.forEach { domains.put(it) }
        prefs.edit()
            .putString(
                KEY_RULES,
                JSONObject()
                    .put("selectedAreaIds", areas)
                    .put("dbUrl", draft.dbUrl)
                    .put("domains", domains)
                    .put("ipRules", JSONArray(draft.ipRules))
                    .toString(),
            )
            .apply()
    }

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_SUBSCRIPTION = "subscription"
        const val KEY_SUBSCRIPTIONS = "subscriptions"
        const val KEY_SELECTED = "selected_id"
        const val KEY_SETTINGS = "settings"
        const val KEY_RULES = "rules"
    }
}
