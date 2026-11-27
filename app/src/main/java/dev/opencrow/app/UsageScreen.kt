package dev.opencrow.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.opencrow.cost.DeepSeekPricing
import dev.opencrow.cost.Usage
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Request-by-request usage, with today's hourly totals laid out like DeepSeek's usage
 * dashboard (cache hit / cache miss / output), so the two can be compared directly.
 */
@Composable
fun UsageScreen(vm: MainViewModel) {
    val (entries, raw) = remember { vm.usageEntries() }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val hourly = remember(entries) {
        entries.filter { it.at.atZone(zone).toLocalDate() == today }
            .groupBy { it.at.atZone(zone).hour }
            .toSortedMap(compareByDescending { it })
            .mapValues { (_, list) ->
                Triple(
                    list.fold(Usage.ZERO) { a, e -> a + e.usage },
                    list.sumOf { DeepSeekPricing.price(it.model, it.at).costUsd(it.usage) },
                    list.size,
                )
            }
    }
    val timeFmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }
    Column(Modifier.fillMaxSize().background(Ds.bgBase).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.screen = Screen.Settings }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Ds.labelPrimary) }
            Text("Request log", fontSize = 18.sp, color = Ds.labelPrimary)
        }
        LazyColumn(
            Modifier.fillMaxSize().navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Label("Today by hour (compare with platform.deepseek.com/usage)") }
            if (hourly.isEmpty()) item { Text("No requests today.", fontSize = 14.sp, color = Ds.labelTertiary) }
            items(hourly.entries.toList()) { (hour, v) ->
                val (u, cost, n) = v
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Ds.layer1).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row {
                        Text("%02d:00–%02d:00".format(hour, (hour + 1) % 24), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
                        Text(usd(cost), fontWeight = FontWeight.SemiBold, color = Ds.labelPrimary)
                    }
                    Stat("Input (cache hit)", u.cacheHitTokens)
                    Stat("Input (cache miss)", u.cacheMissTokens)
                    Stat("Output", u.outputTokens)
                    Stat("Requests", n.toLong())
                }
            }
            item { Label("Each request, newest first (tap to see DeepSeek's raw numbers)") }
            items(entries.take(300)) { e ->
                var open by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxWidth().quietClick { open = !open }.padding(vertical = 6.dp)) {
                    Row {
                        Text(e.at.atZone(zone).format(timeFmt), fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = Ds.labelSecondary)
                        Text(
                            "  ${compact(e.usage.cacheHitTokens)} hit · ${compact(e.usage.cacheMissTokens)} miss · ${compact(e.usage.outputTokens)} out",
                            Modifier.weight(1f), fontSize = 13.sp, color = Ds.labelTertiary,
                        )
                        Text(usd(DeepSeekPricing.price(e.model, e.at).costUsd(e.usage)), fontSize = 13.sp, color = Ds.labelSecondary)
                    }
                    if (open) {
                        Text(
                            "id ${e.requestId ?: "(not recorded)"} · ${e.model}\n${e.requestId?.let { raw[it] } ?: "(raw usage not recorded for this request)"}",
                            Modifier.padding(top = 4.dp), fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Ds.labelCaption,
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = Ds.borderL1)
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, Modifier.padding(top = 8.dp, bottom = 2.dp), fontSize = 13.sp, color = Ds.labelCaption)
}

@Composable
private fun Stat(name: String, value: Long) {
    Row {
        Text(name, Modifier.weight(1f), fontSize = 14.sp, color = Ds.labelTertiary)
        Text("%,d".format(value), fontSize = 14.sp, fontFamily = FontFamily.Monospace, color = Ds.labelSecondary)
    }
}
