package com.nexusai.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

@Composable
internal fun ProviderUsageCard(
    accessToken: String,
    sinhala: Boolean
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var usage by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    fun refreshUsage() {
        if (loading) return
        loading = true
        error = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val token = NexusAuthManager.refreshAccessToken(context, accessToken)
                    val connection = (URL(BuildConfig.BACKEND_BASE_URL + "/provider-usage")
                        .openConnection() as HttpURLConnection)
                    try {
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 12000
                        connection.readTimeout = 15000
                        connection.setRequestProperty("Accept", "application/json")
                        connection.setRequestProperty("Authorization", "Bearer $token")
                        val code = connection.responseCode
                        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                        if (code !in 200..299) {
                            val message = try { JSONObject(body).optString("error") } catch (_: Exception) { "" }
                            throw IllegalStateException(message.ifBlank { "HTTP $code" })
                        }
                        JSONObject(body).takeIf { it.optBoolean("success", false) }
                            ?: throw IllegalStateException("Provider usage unavailable")
                    } finally {
                        connection.disconnect()
                    }
                }
                usage = result
            } catch (exception: Exception) {
                error = exception.message?.take(120).orEmpty().ifBlank { "Usage unavailable" }
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(accessToken) {
        refreshUsage()
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        ),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.DataUsage, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (sinhala) "Gemini / OpenRouter API භාවිතය" else "Gemini / OpenRouter API Usage",
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { refreshUsage() }, enabled = !loading) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, contentDescription = if (sinhala) "යාවත්කාලීන කරන්න" else "Refresh usage")
                }
            }

            val result = usage
            if (result == null) {
                val errorText = when (error) {
                    "PROVIDER_USAGE_MONITOR_DISABLED" ->
                        if (sinhala) "Provider usage monitor එක තවම සක්‍රීය කර නැහැ." else "Provider usage monitor is not enabled yet."
                    "PROVIDER_USAGE_TRACKING_NOT_READY" ->
                        if (sinhala) "Usage tracking සඳහා database migration එක තවම සකස් කර නැහැ." else "Usage tracking database migration is not ready yet."
                    else -> if (error.isNotBlank()) "Usage unavailable: $error"
                        else if (sinhala) "Usage දත්ත ලබාගනිමින්..." else "Loading usage..."
                }
                Text(
                    errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val gemini = result.optJSONObject("gemini")
                val models = gemini?.optJSONArray("models")
                Text("Gemini", fontWeight = FontWeight.SemiBold)
                if (models != null) {
                    for (index in 0 until models.length()) {
                        val model = models.optJSONObject(index) ?: continue
                        val modelName = model.optString("model")
                        val shortName = when (modelName) {
                            "gemini-3.1-flash-lite" -> "3.1 Flash Lite"
                            "gemini-3.5-flash-lite" -> "3.5 Flash Lite"
                            else -> modelName
                        }
                        val today = model.optInt("requestsToday", 0)
                        val dailyLimit = model.optInt("dailyLimit", 500).coerceAtLeast(1)
                        val currentMinute = model.optInt("requestsCurrentMinute", 0)
                        val minuteLimit = model.optInt("perMinuteLimit", 15).coerceAtLeast(1)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(shortName, fontWeight = FontWeight.Medium)
                            Text(
                                String.format(Locale.US, "%d/%d today • %d/%d this minute", today, dailyLimit, currentMinute, minuteLimit),
                                style = MaterialTheme.typography.bodySmall
                            )
                            LinearProgressIndicator(
                                progress = { (today.toFloat() / dailyLimit).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                val openrouter = result.optJSONObject("openrouter")
                if (openrouter != null) {
                    Spacer(Modifier.size(2.dp))
                    Text("OpenRouter fallback", fontWeight = FontWeight.SemiBold)
                    Text(
                        String.format(
                            Locale.US,
                            "%d requests today • %d this minute",
                            openrouter.optInt("requestsToday", 0),
                            openrouter.optInt("requestsCurrentMinute", 0)
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                    val dailySpend = openrouter.optDouble("usageDailyUsd", -1.0)
                    val remaining = openrouter.optDouble("limitRemainingUsd", -1.0)
                    if (dailySpend >= 0.0) {
                        Text(
                            String.format(Locale.US, "Key usage today: \\$%.4f", dailySpend),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (remaining >= 0.0) {
                        Text(
                            String.format(Locale.US, "Key limit remaining: \\$%.4f", remaining),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (!openrouter.optBoolean("available", false)) {
                        Text(
                            if (sinhala) "OpenRouter key usage දත්ත ලබාගත නොහැක." else "OpenRouter key usage details unavailable.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    if (sinhala) {
                        "මෙම ගණන් සියලුම authenticated NEXUS users එකතුවේ project-wide ගණන්ය; එක් user කෙනෙකුගේ ගණන් නොවේ. Gemini සඳහා NEXUS chat attempts පමණයි; embeddings සහ වෙනත් clients ඇතුළත් නොවේ. මෙය Google quota එකේ සජීවී ඉතිරි ප්‍රමාණය නොවේ. Cloudflare Neurons meter එක වෙනමම පවතී."
                    } else {
                        "Counts are project-wide across authenticated NEXUS chat users, not per-user. Gemini counts include NEXUS chat attempts only; embeddings and other clients are excluded. This is not live provider-wide remaining quota. Cloudflare Neurons meter remains separate and unchanged."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
