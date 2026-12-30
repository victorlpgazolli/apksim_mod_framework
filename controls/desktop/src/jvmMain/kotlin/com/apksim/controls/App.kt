package com.apksim.controls

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Icon
import kotlinx.coroutines.delay

private enum class Section(val label: String) {
    Cellular("Cellular"),
    Battery("Battery"),
    Location("Location"),
    Network("Network"),
    Fingerprint("Fingerprint"),
    Record("Record")
}

@Composable
fun App() {
    var snapshot by remember { mutableStateOf(ControlsStore.load()) }
    var section by remember { mutableStateOf(Section.Location) }
    var status by remember { mutableStateOf("Loaded ${ControlsStore.configPath}") }

    Row(modifier = Modifier.fillMaxSize()) {
        NavigationRail(
            modifier = Modifier.fillMaxHeight().padding(top = 8.dp)
        ) {
            Section.entries.forEach { s ->
                NavigationRailItem(
                    selected = section == s,
                    onClick = { section = s },
                    icon = {
                        Icon(
                            when (s) {
                                Section.Cellular -> Icons.Default.SignalCellularAlt
                                Section.Battery -> Icons.Default.BatteryFull
                                Section.Location -> Icons.Default.Place
                                Section.Network -> Icons.Default.Wifi
                                Section.Fingerprint -> Icons.Default.Fingerprint
                                Section.Record -> Icons.Default.Videocam
                            },
                            contentDescription = s.label
                        )
                    },
                    label = { Text(s.label) }
                )
            }
        }

        VerticalDivider()

        Column(
            modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Extended Controls", style = MaterialTheme.typography.headlineSmall)

            when (section) {
                Section.Location -> LocationPanel(snapshot.location) {
                    snapshot = snapshot.copy(location = it)
                }
                Section.Battery -> BatteryPanel(snapshot.battery) {
                    snapshot = snapshot.copy(battery = it)
                }
                Section.Cellular -> CellularPanel(snapshot.cellular) {
                    snapshot = snapshot.copy(cellular = it)
                }
                Section.Network -> NetworkSection(snapshot.network) {
                    snapshot = snapshot.copy(network = it)
                }
                Section.Fingerprint -> FingerprintPanel()
                Section.Record -> RecordPanel()
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = {
                    ControlsStore.save(snapshot)
                    status = "Saved to ${ControlsStore.configPath}"
                }) { Text("Save") }
                OutlinedButton(onClick = {
                    snapshot = ControlsStore.load()
                    status = "Reloaded from ${ControlsStore.configPath}"
                }) { Text("Reload") }
                Text(status, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun LocationPanel(cfg: LocationConfig, onChange: (LocationConfig) -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Location", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(cfg.enabled, { onChange(cfg.copy(enabled = it)) })
                Text("Enabled")
            }
            NumberField("Latitude", cfg.latitude, { onChange(cfg.copy(latitude = it)) })
            NumberField("Longitude", cfg.longitude, { onChange(cfg.copy(longitude = it)) })
            NumberField("Altitude (m)", cfg.altitude, { onChange(cfg.copy(altitude = it)) })
            NumberField("Accuracy (m)", cfg.accuracy, { onChange(cfg.copy(accuracy = it)) })
            Button(onClick = { onChange(cfg.copy(enabled = true)) }) { Text("Set location") }
        }
    }
}

@Composable
private fun BatteryPanel(cfg: BatteryConfig, onChange: (BatteryConfig) -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Battery", style = MaterialTheme.typography.titleMedium)
            NumberField("Level (0-${cfg.scale})", cfg.level.toDouble(), { onChange(cfg.copy(level = it.toInt().coerceIn(0, cfg.scale))) })
            NumberField("Scale", cfg.scale.toDouble(), { onChange(cfg.copy(scale = it.toInt().coerceAtLeast(1))) })
            NumberField("Status (1-5)", cfg.status.toDouble(), { onChange(cfg.copy(status = it.toInt())) })
            NumberField("Health (1-7)", cfg.health.toDouble(), { onChange(cfg.copy(health = it.toInt())) })
            NumberField("Plugged (0-7)", cfg.plugged.toDouble(), { onChange(cfg.copy(plugged = it.toInt())) })
            NumberField("Voltage (mV)", cfg.voltage.toDouble(), { onChange(cfg.copy(voltage = it.toInt())) })
            NumberField("Temperature (0.1C)", cfg.temperature.toDouble(), { onChange(cfg.copy(temperature = it.toInt())) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(cfg.charging, { onChange(cfg.copy(charging = it)) })
                Text("Charging")
            }
            OutlinedTextField(cfg.technology, { onChange(cfg.copy(technology = it)) }, label = { Text("Technology") })
        }
    }
}

@Composable
private fun CellularPanel(cfg: CellularConfig, onChange: (CellularConfig) -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Cellular", style = MaterialTheme.typography.titleMedium)
            NumberField("Network type", cfg.networkType.toDouble(), { onChange(cfg.copy(networkType = it.toInt())) })
            NumberField("Data network type", cfg.dataNetworkType.toDouble(), { onChange(cfg.copy(dataNetworkType = it.toInt())) })
            NumberField("Voice network type", cfg.voiceNetworkType.toDouble(), { onChange(cfg.copy(voiceNetworkType = it.toInt())) })
            NumberField("Signal (dBm)", cfg.signalDbm.toDouble(), { onChange(cfg.copy(signalDbm = it.toInt())) })
            NumberField("Voice state", cfg.voiceState.toDouble(), { onChange(cfg.copy(voiceState = it.toInt())) })
            NumberField("Data state", cfg.dataState.toDouble(), { onChange(cfg.copy(dataState = it.toInt())) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(cfg.roaming, { onChange(cfg.copy(roaming = it)) })
                Text("Roaming")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(cfg.metered, { onChange(cfg.copy(metered = it)) })
                Text("Metered")
            }
            OutlinedTextField(cfg.operatorName, { onChange(cfg.copy(operatorName = it)) }, label = { Text("Operator name") })
            OutlinedTextField(cfg.operator, { onChange(cfg.copy(operator = it)) }, label = { Text("Operator (MCCMNC)") })
            OutlinedTextField(cfg.simOperator, { onChange(cfg.copy(simOperator = it)) }, label = { Text("SIM operator") })
            OutlinedTextField(cfg.simOperatorName, { onChange(cfg.copy(simOperatorName = it)) }, label = { Text("SIM operator name") })
        }
    }
}

@Composable
private fun NetworkSection(cfg: NetworkConfig, onChange: (NetworkConfig) -> Unit) {
    var requests by remember { mutableStateOf<List<CapturedRequest>>(emptyList()) }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        while (true) {
            requests = NetworkLog.load()
            delay(500)
        }
    }

    val selected = requests.firstOrNull { it.id == selectedId }

    NetworkProxyCard(cfg, onChange)

    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("HTTP requests", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        NetworkLog.clear()
                        requests = emptyList()
                        selectedId = null
                        status = "Log cleared"
                    }) { Text("Clear") }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                "Live capture from the apksim process (network-log.jsonl). Click a row for the raw request.",
                style = MaterialTheme.typography.bodySmall
            )

            if (requests.isEmpty()) {
                Text(
                    "No requests yet — run the test app or any HTTP traffic.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                // Column header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Method",
                        modifier = Modifier.width(72.dp),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        "URL",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        "Size",
                        modifier = Modifier.width(72.dp),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                HorizontalDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    requests.forEach { req ->
                        val isSelected = req.id == selectedId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedId = req.id }
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surface
                                )
                                .padding(vertical = 6.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                req.method,
                                modifier = Modifier.width(72.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                            Text(
                                req.url,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                formatSize(req.size),
                                modifier = Modifier.width(72.dp),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                HorizontalDivider()

                Text("Raw request", style = MaterialTheme.typography.titleSmall)
                val rawText = selected?.raw
                if (rawText == null) {
                    Text(
                        "Select a request to view headers and body.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val display = buildString {
                        append("=== ${selected.method} ${selected.url} ===\n")
                        append("Size: ${selected.size} bytes\n")
                        append("Time: ${selected.ts}\n\n")
                        append(rawText)
                    }
                    Text(
                        display,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun NetworkProxyCard(cfg: NetworkConfig, onChange: (NetworkConfig) -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Network / Proxy", style = MaterialTheme.typography.titleMedium)
            Text(
                "App traffic always goes through the local capture proxy (shown above). " +
                    "Optionally chain an external MITM proxy; install its CA with scripts/install_ca.sh.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(cfg.enabled, { onChange(cfg.copy(enabled = it)) })
                Text("Chain external proxy")
            }
            OutlinedTextField(
                cfg.host,
                { onChange(cfg.copy(host = it)) },
                label = { Text("Proxy host") },
                singleLine = true,
                enabled = cfg.enabled
            )
            OutlinedTextField(
                cfg.port.toString(),
                { text -> text.toIntOrNull()?.let { onChange(cfg.copy(port = it)) } },
                label = { Text("Proxy port") },
                singleLine = true,
                enabled = cfg.enabled
            )
            OutlinedTextField(
                cfg.nonProxyHosts,
                { onChange(cfg.copy(nonProxyHosts = it)) },
                label = { Text("nonProxyHosts (| separated)") },
                singleLine = true,
                enabled = true
            )
            Text(
                "Example: host 127.0.0.1, port 8080 (mitmproxy default). " +
                    "Changes apply on next apksim-shim launch.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun formatSize(n: Int): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> String.format("%.1f KB", n / 1024.0)
    else -> String.format("%.1f MB", n / (1024.0 * 1024.0))
}

@Composable
private fun FingerprintPanel() {
    Card {
        Column(Modifier.padding(16.dp)) {
            Text("Fingerprint", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("Coming soon", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun RecordPanel() {
    Card {
        Column(Modifier.padding(16.dp)) {
            Text("Record", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text("Coming soon", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun NumberField(label: String, value: Double, onChange: (Double) -> Unit) {
    OutlinedTextField(
        value = value.toString(),
        onValueChange = { text -> text.toDoubleOrNull()?.let(onChange) },
        label = { Text(label) },
        singleLine = true
    )
}
