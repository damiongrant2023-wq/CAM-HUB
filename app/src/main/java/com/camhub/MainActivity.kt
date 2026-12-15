package com.camhub

import android.net.Uri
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import android.view.ViewGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var devices by mutableStateOf(listOf<DiscoveredDevice>())
    private var isScanning by mutableStateOf(false)
    private var statusText by mutableStateOf("Ready to scan")
    private var autoStreamAddress by mutableStateOf<String?>(null)
    private var savedCameraEndpoints by mutableStateOf(setOf<String>())
    private val credentialStore by lazy { CameraCredentialStore(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CamHubTheme {
                Dashboard(
                    devices = devices,
                    isScanning = isScanning,
                    statusText = statusText,
                    autoStreamAddress = autoStreamAddress,
                    savedCameraEndpoints = savedCameraEndpoints,
                    onScan = ::startScan,
                    onConnectOnvif = ::connectOnvif,
                    onForgetCredentials = ::forgetCredentials
                )
            }
        }
    }

    private fun startScan() {
        if (isScanning) return
        isScanning = true
        devices = emptyList()
        autoStreamAddress = null
        statusText = "Scanning local network..."

        lifecycleScope.launch(Dispatchers.Main) {
            val scanner = DeviceScanner(this@MainActivity)
            val discovered = mutableListOf<DiscoveredDevice>()
            val count = try {
                scanner.scan { device ->
                    synchronized(discovered) { discovered += device }
                    lifecycleScope.launch(Dispatchers.Main) {
                        devices = (devices + device).distinctBy {
                            "${it.address}|${it.protocol}|${it.endpoint.orEmpty()}"
                        }
                    }
                }
            } catch (_: Exception) {
                -1
            }

            isScanning = false
            statusText = when {
                count < 0 -> "Scan failed — check Wi-Fi and network permissions"
                count == 0 -> "No compatible cameras found"
                count == 1 -> "1 device found; checking for a live stream..."
                else -> "$count devices found; checking for a live stream..."
            }
            val cameras = synchronized(discovered) {
                discovered.filter { it.protocol == "ONVIF" && !it.endpoint.isNullOrBlank() }
            }
            savedCameraEndpoints = withContext(Dispatchers.IO) {
                cameras.mapNotNull { camera ->
                    camera.credentialKey().takeIf(credentialStore::hasSavedLogin)
                }.toSet()
            }
            if (count >= 0 && cameras.isNotEmpty()) {
                var authenticationRequired = false
                var lastError: Exception? = null
                for (camera in cameras) {
                    try {
                        val credentials = withContext(Dispatchers.IO) {
                            credentialStore.load(camera.credentialKey())
                        }
                        val stream = withContext(Dispatchers.IO) {
                            OnvifClient().getStreamUri(
                                camera.endpoint!!,
                                credentials?.username.orEmpty(),
                                credentials?.password.orEmpty()
                            )
                        }
                        autoStreamAddress = stream.withRtspCredentials(
                            camera.endpoint!!,
                            credentials?.username.orEmpty(),
                            credentials?.password.orEmpty()
                        )
                        statusText = "Live feed connected: ${camera.name}"
                        break
                    } catch (_: OnvifAuthenticationException) {
                        authenticationRequired = true
                    } catch (error: Exception) {
                        lastError = error
                    }
                }
                if (autoStreamAddress == null) {
                    statusText = when {
                        authenticationRequired -> "Camera found; enter its credentials below to connect."
                        lastError != null -> "Camera found, but automatic connection failed: ${lastError.message ?: "check camera support"}"
                        else -> "Camera found, but no compatible stream was returned."
                    }
                }
            } else if (count > 0) {
                statusText = "Devices found, but none exposed an automatic ONVIF stream."
            }
        }
    }

    private fun connectOnvif(
        device: DiscoveredDevice,
        username: String,
        password: String,
        rememberCredentials: Boolean
    ) {
        val endpoint = device.endpoint ?: return
        lifecycleScope.launch(Dispatchers.Main) {
            statusText = "Connecting to ${device.name}..."
            try {
                val stream = withContext(Dispatchers.IO) {
                    OnvifClient().getStreamUri(endpoint, username, password)
                }
                var loginSaved = false
                var persistenceError: String? = null
                val credentialKey = device.credentialKey()
                if (rememberCredentials && username.isNotBlank()) {
                    try {
                        withContext(Dispatchers.IO) {
                            credentialStore.save(credentialKey, username, password)
                        }
                        loginSaved = true
                    } catch (error: Exception) {
                        persistenceError = error.message ?: "storage error"
                    }
                } else if (!rememberCredentials) {
                    try {
                        withContext(Dispatchers.IO) {
                            if (credentialStore.hasSavedLogin(credentialKey)) {
                                credentialStore.forget(credentialKey)
                            }
                        }
                    } catch (error: Exception) {
                        persistenceError = error.message ?: "storage error"
                    }
                }
                if (loginSaved) {
                    savedCameraEndpoints = savedCameraEndpoints + credentialKey
                } else if (!rememberCredentials) {
                    savedCameraEndpoints = savedCameraEndpoints - credentialKey
                }
                autoStreamAddress = stream.withRtspCredentials(endpoint, username, password)
                statusText = persistenceError?.let {
                    "Live feed connected, but login could not be saved: $it"
                } ?: "Live feed connected: ${device.name}"
            } catch (error: Exception) {
                statusText = error.message ?: "Could not connect to ${device.name}."
            }
        }

        private fun forgetCredentials(device: DiscoveredDevice) {
            val endpoint = device.endpoint ?: return
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val credentialKey = device.credentialKey()
                    credentialStore.forget(credentialKey)
                    withContext(Dispatchers.Main) {
                        savedCameraEndpoints = savedCameraEndpoints - credentialKey
                        statusText = "Saved login removed for ${device.name}."
                    }
                } catch (error: Exception) {
                    withContext(Dispatchers.Main) {
                        statusText = error.message ?: "Could not remove the saved camera login."
                    }
                }
            }
        }
    }
}

private fun DiscoveredDevice.credentialKey(): String =
    stableId?.takeIf(String::isNotBlank) ?: endpoint ?: address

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
    autoStreamAddress: String?,
    savedCameraEndpoints: Set<String>,
    onScan: () -> Unit,
    onConnectOnvif: (DiscoveredDevice, String, String, Boolean) -> Unit,
    onForgetCredentials: (DiscoveredDevice) -> Unit
) {
    LaunchedEffect(Unit) { onScan() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onScan()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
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

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(top = 18.dp, bottom = 24.dp)
            ) {
                item {
                    StatusCard(
                        isScanning = isScanning,
                        statusText = statusText,
                        deviceCount = devices.size,
                        onScan = onScan
                    )
                }
                item {
                    LiveFeedSection(
                        devices = devices,
                        autoStreamAddress = autoStreamAddress,
                        savedCameraEndpoints = savedCameraEndpoints,
                        onConnectOnvif = onConnectOnvif,
                        onForgetCredentials = onForgetCredentials
                    )
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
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
                }
                if (devices.isEmpty() && !isScanning) {
                    item { EmptyState("No devices discovered yet") }
                } else {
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

@Composable
private fun LiveFeedSection(
    devices: List<DiscoveredDevice>,
    autoStreamAddress: String?,
    savedCameraEndpoints: Set<String>,
    onConnectOnvif: (DiscoveredDevice, String, String, Boolean) -> Unit,
    onForgetCredentials: (DiscoveredDevice) -> Unit
) {
    val context = LocalContext.current
    var streamAddress by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var rememberLogin by remember { mutableStateOf(true) }
    var streamUri by remember { mutableStateOf<Uri?>(null) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var inputError by remember { mutableStateOf<String?>(null) }
    val currentPlaybackError by rememberUpdatedState<(String) -> Unit> {
        playbackError = it
    }

    val player = remember {
        ExoPlayer.Builder(context).build()
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                currentPlaybackError("Could not play this stream (${error.errorCodeName}).")
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(streamUri) {
        player.stop()
        player.clearMediaItems()
        playbackError = null
        streamUri?.let {
            player.setMediaItem(MediaItem.fromUri(it))
            player.prepare()
            player.playWhenReady = true
        }
    }
    LaunchedEffect(autoStreamAddress) {
        if (!autoStreamAddress.isNullOrBlank()) {
            streamUri = Uri.parse(autoStreamAddress)
            playbackError = null
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "LIVE FEED",
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                letterSpacing = 0.8.sp,
                color = Ink
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .background(Color(0xFF101722), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (streamUri == null) {
                    Text(
                        text = "Enter a camera stream address to view live video",
                        color = Color.White,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                } else {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black, RoundedCornerShape(12.dp)),
                        factory = { viewContext ->
                            PlayerView(viewContext).apply {
                                this.player = player
                                useController = true
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                        },
                        update = { it.player = player }
                    )
                }
            }
            OutlinedTextField(
                value = streamAddress,
                onValueChange = {
                    streamAddress = it
                    inputError = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("RTSP / HLS / video URL") },
                placeholder = { Text("rtsp://192.168.1.20:554/stream1") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = inputError != null,
                supportingText = inputError?.let { message -> ({ Text(message) }) }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Username (optional)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Password (optional)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(
                    checked = rememberLogin,
                    onCheckedChange = { rememberLogin = it }
                )
                Text("Remember login encrypted on this phone", fontSize = 13.sp, color = Muted)
            }
            devices.filter { it.protocol == "ONVIF" && !it.endpoint.isNullOrBlank() }.forEach { device ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Button(
                        onClick = { onConnectOnvif(device, username, password, rememberLogin) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("CONNECT ${device.name.uppercase()}")
                    }
                    device.credentialKey().takeIf { it in savedCameraEndpoints }?.let {
                        TextButton(onClick = { onForgetCredentials(device) }) {
                            Text("FORGET SAVED LOGIN", color = Muted)
                        }
                    }
                }
            }
            Button(
                onClick = {
                    try {
                        streamUri = createStreamUri(streamAddress, username, password)
                        inputError = null
                        playbackError = null
                    } catch (error: IllegalArgumentException) {
                        streamUri = null
                        inputError = error.message ?: "Enter a valid stream URL."
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (streamUri == null) "CONNECT TO STREAM" else "RECONNECT")
            }
            playbackError?.let {
                Text(text = it, color = Color(0xFFB3261E), fontSize = 13.sp)
            }
            Text(
                text = "Saved camera logins are encrypted with Android Keystore and can be forgotten here. They are never uploaded.",
                color = Muted,
                fontSize = 12.sp
            )
        }
    }
}

private fun createStreamUri(address: String, username: String, password: String): Uri {
    val input = address.trim()
    val uri = Uri.parse(input)
    val scheme = uri.scheme?.lowercase()
    require(scheme in setOf("rtsp", "http", "https")) {
        "Use an RTSP, HTTP, or HTTPS stream URL."
    }
    val authority = uri.encodedAuthority
    require(!authority.isNullOrBlank() && !authority.contains('@')) {
        "Enter the stream URL without embedded login details; use the username and password fields."
    }
    val streamPath = uri.encodedPath.orEmpty()
    require(scheme != "rtsp" || streamPath.isNotEmpty()) {
        "The RTSP URL must include the camera's stream path."
    }
    val credentials = if (username.isNotBlank() || password.isNotBlank()) {
        "${Uri.encode(username)}:${Uri.encode(password)}@"
    } else {
        ""
    }
    return Uri.Builder()
        .scheme(scheme)
        .encodedAuthority(credentials + authority)
        .encodedPath(uri.encodedPath)
        .encodedQuery(uri.encodedQuery)
        .encodedFragment(uri.encodedFragment)
        .build()
}

private fun String.withRtspCredentials(
    deviceServiceUrl: String,
    username: String,
    password: String
): String {
    if (username.isBlank()) return this
    val stream = Uri.parse(this)
    if (stream.encodedAuthority.isNullOrBlank() || stream.encodedAuthority!!.contains('@')) return this
    val deviceHost = Uri.parse(deviceServiceUrl).host
    if (!stream.host.equals(deviceHost, ignoreCase = true)) return this
    val authority = "${Uri.encode(username)}:${Uri.encode(password)}@${stream.encodedAuthority}"
    return stream.buildUpon().encodedAuthority(authority).build().toString()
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
