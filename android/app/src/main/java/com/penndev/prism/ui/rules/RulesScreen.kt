package com.penndev.prism.ui.rules

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.penndev.prism.R
import com.penndev.prism.data.GEO_BYPASS
import com.penndev.prism.data.GEO_LOCAL
import com.penndev.prism.data.GEO_SELECTED
import com.penndev.prism.ui.PrismUiState
import com.penndev.prism.ui.components.PreferenceDivider
import com.penndev.prism.ui.components.PreferenceRow
import com.penndev.prism.vpn.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    state: PrismUiState,
    onOpenRules: () -> Unit,
    onOpenGeo: () -> Unit,
) {
    val rules = state.rules
    // 规则可能有几万行，放后台解析，算完之前不显示个数。first 是域名数，second 是网段数。
    val counts by produceState<Pair<Int, Int>?>(null, rules.lines) {
        value = withContext(Dispatchers.Default) {
            val parsed = rules.lines.mapNotNull { VpnController.parseRuleLine(it) }
            val ip = parsed.count { it.addr != null }
            (parsed.size - ip) to ip
        }
    }
    val listValue = counts?.let { (domainCount, ipCount) ->
        val domainLabel = stringResource(R.string.rules_domain_count, domainCount)
        val ipLabel = stringResource(R.string.rules_ip_count, ipCount)
        when {
            domainCount == 0 && ipCount == 0 -> stringResource(R.string.rules_domain_empty)
            ipCount == 0 -> domainLabel
            domainCount == 0 -> ipLabel
            else -> "$domainLabel · $ipLabel"
        }
    }
    val geoValue = stringResource(
        when (rules.geoMode) {
            GEO_LOCAL -> R.string.rules_geo_local
            GEO_BYPASS -> R.string.rules_geo_bypass
            GEO_SELECTED -> R.string.rules_geo_selected
            else -> R.string.rules_geo_global
        },
    )

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.nav_rules)) },
            windowInsets = WindowInsets(0),
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                // 统计文字较长，放右侧会把标题挤成窄列，所以接在说明下面。
                val domainDesc = stringResource(R.string.rules_entry_domain_desc)
                PreferenceRow(
                    title = stringResource(R.string.rules_entry_domain),
                    description = listValue?.let { "$domainDesc\n$it" } ?: domainDesc,
                    onClick = onOpenRules,
                )
                PreferenceDivider()
                PreferenceRow(
                    title = stringResource(R.string.rules_entry_geo),
                    description = stringResource(R.string.rules_entry_geo_desc),
                    value = geoValue,
                    onClick = onOpenGeo,
                )
            }
        }
    }
}
