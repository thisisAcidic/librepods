package me.kavishdevar.librepods.presentation.screens

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import me.kavishdevar.librepods.R
import me.kavishdevar.librepods.health.HeartRateMonitor
import me.kavishdevar.librepods.presentation.components.StyledSlider
import me.kavishdevar.librepods.presentation.components.StyledToggle
import me.kavishdevar.librepods.presentation.theme.DesignSystem
import me.kavishdevar.librepods.presentation.theme.LocalDesignSystem
import kotlin.math.roundToInt

@Composable
fun HeartRateScreen() {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val bpm by HeartRateMonitor.bpm.collectAsState()
    var enabled by remember { mutableStateOf(preferences.getBoolean(HeartRateMonitor.PREFERENCE, false)) }
    var alert by remember { mutableStateOf(preferences.getBoolean(HeartRateMonitor.PREFERENCE_ALERT, false)) }
    var limit by remember {
        mutableFloatStateOf(preferences.getInt(HeartRateMonitor.PREFERENCE_LIMIT, HeartRateMonitor.DEFAULT_LIMIT).toFloat())
    }
    var healthConnect by remember {
        mutableStateOf(context.checkSelfPermission(HeartRateMonitor.HEALTH_PERMISSION) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { healthConnect = it }

    val m3eEnabled = LocalDesignSystem.current == DesignSystem.Material
    val topPadding = if (m3eEnabled) 0.dp else WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 84.dp
    val bottomPadding = if (m3eEnabled) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(modifier = Modifier.height(topPadding))
        Text(
            text = when {
                bpm != null -> stringResource(R.string.heart_rate_bpm, bpm!!)
                enabled -> stringResource(R.string.heart_rate_waiting)
                else -> stringResource(R.string.off)
            },
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp)
        )
        StyledToggle(
            label = stringResource(R.string.heart_rate_measure),
            description = stringResource(R.string.heart_rate_measure_description),
            checked = enabled,
            onCheckedChange = {
                enabled = it
                preferences.edit { putBoolean(HeartRateMonitor.PREFERENCE, it) }
            }
        )
        StyledToggle(
            label = stringResource(R.string.heart_rate_alert),
            description = stringResource(R.string.heart_rate_alert_description),
            checked = alert,
            onCheckedChange = {
                alert = it
                preferences.edit { putBoolean(HeartRateMonitor.PREFERENCE_ALERT, it) }
            }
        )
        if (alert) {
            StyledSlider(
                label = stringResource(R.string.heart_rate_alert_threshold),
                value = limit,
                onValueChange = {
                    limit = it
                    preferences.edit { putInt(HeartRateMonitor.PREFERENCE_LIMIT, it.roundToInt()) }
                },
                valueRange = 100f..200f,
                description = stringResource(R.string.heart_rate_bpm, limit.roundToInt()),
                independent = true
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            StyledToggle(
                label = stringResource(R.string.heart_rate_health_connect),
                description = stringResource(R.string.heart_rate_health_connect_description),
                checked = healthConnect,
                enabled = !healthConnect,
                onCheckedChange = { if (it) permission.launch(HeartRateMonitor.HEALTH_PERMISSION) }
            )
        }
        Spacer(modifier = Modifier.height(bottomPadding))
    }
}
