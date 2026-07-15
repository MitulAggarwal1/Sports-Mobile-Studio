package com.golfcam.app.ui.screens

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.golfcam.app.data.LocalCapture
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoBankScreen(
    captures: List<LocalCapture>,
    loading: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenCapture: (LocalCapture) -> Unit
) {
    val context = LocalContext.current
    val totalBytes = captures.sumOf(LocalCapture::totalBytes)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Video bank")
                        Text(
                            "${captures.size} ${if (captures.size == 1) "session" else "sessions"}  •  " +
                                Formatter.formatShortFileSize(context, totalBytes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to cameras")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !loading) {
                        Icon(Icons.Default.Refresh, "Refresh video bank")
                    }
                }
            )
        }
    ) { padding ->
        when {
            loading && captures.isEmpty() -> Box(
                Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }

            captures.isEmpty() -> EmptyVideoBank(
                Modifier.fillMaxSize().padding(padding)
            )

            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 280.dp),
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(captures, key = LocalCapture::id) { capture ->
                    CaptureBankCard(capture, onOpenCapture)
                }
            }
        }
    }
}

@Composable
private fun EmptyVideoBank(modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                Icons.Default.VideoLibrary,
                null,
                modifier = Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("No saved swings yet", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Completed real-camera recordings will appear here automatically.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CaptureBankCard(
    capture: LocalCapture,
    onOpenCapture: (LocalCapture) -> Unit
) {
    val context = LocalContext.current
    ElevatedCard(onClick = { onOpenCapture(capture) }) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Icon(
                        Icons.Default.VideoLibrary,
                        null,
                        modifier = Modifier.padding(14.dp).size(30.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        formatCaptureDate(capture.capturedAtMillis),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        Formatter.formatShortFileSize(context, capture.totalBytes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AngleBadge("FACE-ON", capture.faceBytes, Modifier.weight(1f))
                AngleBadge("DTL", capture.dtlBytes, Modifier.weight(1f))
            }

            FilledTonalButton(
                onClick = { onOpenCapture(capture) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.PlayCircle, null)
                Spacer(Modifier.width(8.dp))
                Text("Open dual review")
            }
        }
    }
}

@Composable
private fun AngleBadge(label: String, bytes: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                Formatter.formatShortFileSize(context, bytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private val captureDateFormatter: DateTimeFormatter = DateTimeFormatter
    .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault())

private fun formatCaptureDate(timestamp: Long): String =
    captureDateFormatter.format(Instant.ofEpochMilli(timestamp))
