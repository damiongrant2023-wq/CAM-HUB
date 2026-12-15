package com.camhub

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var devices by mutableStateOf(listOf<DiscoveredDevice>())
    private var isScanning by mutableStateOf(false)
    private var statusText by mutableStateOf("Ready to scan")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CamHubTheme {
                Dashboard(
                    devices = devices,
                    isScanning = isScanning,
                    statusText = statusText,
                    onScan = ::startScan
                )
            }
        }
    }

    private fun startScan() {
        if (isScanning) return
        isScanning = true
        devices = emptyList()
        statusText = "Scanning local network..."

        lifecycleScope.launch(Dispatchers.Main) {
            val scanner = DeviceScanner(this@MainActivity)
            val count = try {
                scanner.scan { device ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        devices = (devices + device).distinctBy {
                            "${it.address}|${it.protocol}|${it.endpoint.orEmpty()}"
                        }
                    }
                }
            } catch (_: Exception) {
                -1
            }

            withContext(Dispatchers.Main) {
                isScanning = false
                statusText = when {
                    count < 0 -> "Scan failed — check Wi-Fi and network permissions"
                    count == 0 -> "No compatible cameras found"
                    count == 1 -> "1 device found"
                    else -> "$count devices found"
                }
            }
        }
    }
}

private val Ink = Color(0xFF152238)
private val Blue = Color(0xFF1769E0)
private val PaleBlue = Color(0xFFEAF2FF)
private val SurfaceGray = Color(0xFFF5F7FB)
private val Muted = Color(0xFF697386)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CamHubTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = Blue,
            background = SurfaceGray,
            surface = Color.White
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Dashboard(
    devices: List<DiscoveredDevice>,
    isScanning: Boolean,
    statusText: String,
    onScan: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = SurfaceGray
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Text(
                        text = "CAM HUB",
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.sp,
                        color = Ink
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp)
            ) {
                Spacer(Modifier.height(18.dp))
                StatusCard(
                    isScanning = isScanning,
                    statusText = statusText,
                    deviceCount = devices.size,
                    onScan = onScan
                )
                Spacer(Modifier.height(22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "DISCOVERED DEVICES",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        letterSpacing = 0.8.sp,
                        color = Muted
                    )
                    Text(
                        text = "${devices.size}",
                        fontWeight = FontWeight.Bold,
                        color = Blue
                    )
                }

                Spacer(Modifier.height(10.dp))

                if (devices.isEmpty() && !isScanning) {
                    EmptyState(statusText)
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(devices, key = {
                            "${it.address}|${it.protocol}|${it.endpoint.orEmpty()}"
                        }) { device ->
                            DeviceCard(device)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    isScanning: Boolean,
    statusText: String,
    deviceCount: Int,
    onScan: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(PaleBlue, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 3.dp,
                            color = Blue
                        )
                    } else {
                        Text(
                            text = if (deviceCount > 0) "✓" else "◎",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Blue
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isScanning) "Searching..." else "Local network",
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = Ink
                    )
                    Text(
                        text = statusText,
                        color = Muted,
                        fontSize = 13.sp
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = onScan,
                enabled = !isScanning,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Blue,
                    disabledContainerColor = Color(0xFFAFC8EA)
                )
            ) {
                Text(
                    text = if (isScanning) "SCANNING" else "SCAN",
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.2.sp
                )
            }
        }
    }
}

@Composable
private fun EmptyState(statusText: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "CAM",
                fontSize = 40.sp,
                fontWeight = FontWeight.Light,
                color = Color(0xFFC6CFDC)
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = statusText,
                color = Muted,
                fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun DeviceCard(device: DiscoveredDevice) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(PaleBlue, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "C",
                    fontWeight = FontWeight.Bold,
                    color = Blue
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                    maxLines = 1
                )
                Text(
                    text = "${device.address} · ${device.protocol}",
                    color = Muted,
                    fontSize = 13.sp
                )
                device.endpoint?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        color = Muted,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
