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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.penndev.prism.R
import com.penndev.prism.ui.PrismUiState
import com.penndev.prism.ui.components.PreferenceDivider
import com.penndev.prism.ui.components.PreferenceRow
import com.penndev.prism.vpn.VpnController

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    state: PrismUiState,
    onOpenDomain: () -> Unit,
    onOpenIp: () -> Unit,
    onOpenGeo: () -> Unit,
) {
    val rules = state.rules
    val domainCount = rules.domains.count { line ->
        android.util.Patterns.DOMAIN_NAME.matcher(line.substringBefore(',').trim()).matches()
    }
    val domainValue = if (domainCount == 0) {
        stringResource(R.string.rules_domain_empty)
    } else {
        stringResource(R.string.rules_domain_count, domainCount)
    }
    val ipCount = rules.ipRules.count { line ->
        VpnController.parseIp(line.substringBefore(',').substringBefore('/').trim()) != null
    }
    val ipValue = if (ipCount == 0) {
        stringResource(R.string.rules_domain_empty)
    } else {
        stringResource(R.string.rules_ip_count, ipCount)
    }
    val geoValue = if (rules.selectedAreaIds.isEmpty()) {
        stringResource(R.string.rules_geo_all_proxy)
    } else {
        stringResource(R.string.rules_selected_count, rules.selectedAreaIds.size)
    }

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
                PreferenceRow(
                    title = stringResource(R.string.rules_entry_domain),
                    description = stringResource(R.string.rules_entry_domain_desc),
                    value = domainValue,
                    onClick = onOpenDomain,
                )
                PreferenceDivider()
                PreferenceRow(
                    title = stringResource(R.string.rules_entry_ip),
                    description = stringResource(R.string.rules_entry_ip_desc),
                    value = ipValue,
                    onClick = onOpenIp,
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
