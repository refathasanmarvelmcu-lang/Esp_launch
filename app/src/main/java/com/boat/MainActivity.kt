package com.boat

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.io.OutputStream
import java.util.UUID
import kotlin.math.*

private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

private data class PairedBtDevice(val name: String, val address: String)

private data class BoatTheme(
    val id: String,
    val label: String,
    val bgStart: Color,
    val bgEnd: Color,
    val accent: Color
)

private val BOAT_THEMES = listOf(
    BoatTheme("marine", "Marine", Color(0xFF1E3A5F), Color(0xFF0A192F), Color(0xFF56CCF2)),
    BoatTheme("slate", "Slate", Color(0xFF1E293B), Color(0xFF0F172A), Color(0xFF38BDF8)),
    BoatTheme("oled", "OLED", Color(0xFF111827), Color(0xFF030712), Color(0xFF22D3EE)),
    BoatTheme("carbon", "Carbon", Color(0xFF27272A), Color(0xFF09090B), Color(0xFFF59E0B))
)

private val MetalHorizontalBrush = Brush.horizontalGradient(
    listOf(Color(0xFF7B828D), Color(0xFFF1F5F9), Color(0xFFAEB6C2), Color(0xFF5A616B))
)
private val MetalVerticalBrush = Brush.verticalGradient(
    listOf(Color(0xFFF8FAFC), Color(0xFFCBD5E1), Color(0xFF64748B), Color(0xFFE2E8F0))
)

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null

    private var statusState by mutableStateOf("Disconnected")
    private var connectedState by mutableStateOf(false)
    private var connectedDeviceName by mutableStateOf("ESP32_LAUNCH")

    private var onPermissionsResultCallback: ((Boolean) -> Unit)? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val granted = grants.values.all { it }
            onPermissionsResultCallback?.invoke(granted)
        }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Exception) {}

        val prefs = getSharedPreferences("boat_settings", Context.MODE_PRIVATE)

        setContent {
            var powerEnabled by remember { mutableStateOf(true) }
            var throttle by remember { mutableFloatStateOf(0f) }
            var steeringDeg by remember { mutableFloatStateOf(0f) }
            var lastPacket by remember { mutableStateOf("S") }

            val maxSteerDeg = 60f
            var txDelayMs by remember { mutableLongStateOf(prefs.getLong("tx_delay", 80L)) }
            var autoCenter by remember { mutableStateOf(prefs.getBoolean("auto_center", true)) }
            var autoReconnect by remember { mutableStateOf(prefs.getBoolean("auto_reconnect", true)) }
            var themeId by remember { mutableStateOf(prefs.getString("theme_id", "marine") ?: "marine") }
            var customBgUri by remember { mutableStateOf(prefs.getString("bg_uri", null)) }

            var showSettings by remember { mutableStateOf(false) }
            var showDevicePicker by remember { mutableStateOf(false) }

            var btEnabled by remember { mutableStateOf(false) }
            var pairedDevices by remember { mutableStateOf<List<PairedBtDevice>>(emptyList()) }
            var selectedAddress by remember { mutableStateOf(prefs.getString("last_bt_address", null)) }

            val currentTheme = BOAT_THEMES.firstOrNull { it.id == themeId } ?: BOAT_THEMES.first()

            val enableBtLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                btEnabled = isBluetoothEnabled()
                if (btEnabled && hasBtConnectPermission()) {
                    pairedDevices = readPairedDevices()
                }
            }

            val pickImageLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.GetContent()
            ) { uri: Uri? ->
                if (uri != null) {
                    try {
                        contentResolver.takePersistableUriPermission(
                            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: Exception) {}
                    customBgUri = uri.toString()
                    prefs.edit().putString("bg_uri", uri.toString()).apply()
                }
            }

            val customBgBitmap = remember(customBgUri) {
                customBgUri?.let { uriStr ->
                    try {
                        contentResolver.openInputStream(Uri.parse(uriStr))?.use {
                            BitmapFactory.decodeStream(it)?.asImageBitmap()
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
            }

            LaunchedEffect(Unit) {
                btEnabled = isBluetoothEnabled()
                ensureBtPermissions { granted ->
                    if (granted && isBluetoothEnabled()) {
                        pairedDevices = readPairedDevices()
                    }
                }
                if (btEnabled && hasBtConnectPermission()) {
                    pairedDevices = readPairedDevices()
                }
            }

            LaunchedEffect(autoReconnect, selectedAddress) {
                while (isActive) {
                    delay(4000L)
                    val addr = selectedAddress
                    if (
                        autoReconnect &&
                        !connectedState &&
                        !addr.isNullOrBlank() &&
                        isBluetoothEnabled() &&
                        hasBtConnectPermission()
                    ) {
                        connectToAddress(addr, prefs)
                    }
                }
            }

            val expoThrottle = remember(throttle) { applyExpo(throttle, 1.3f) }
            val livePacket = remember(powerEnabled, expoThrottle, steeringDeg) {
                if (!powerEnabled) "S"
                else buildPacket(
                    throttle = expoThrottle,
                    steeringDeg = steeringDeg,
                    maxSteerDeg = maxSteerDeg
                )
            }

            LaunchedEffect(connectedState, livePacket, txDelayMs) {
                lastPacket = livePacket
                if (!connectedState) return@LaunchedEffect
                while (isActive) {
                    sendPacket(livePacket)
                    delay(txDelayMs)
                }
            }

            val fVal = (abs(expoThrottle) * 99f).roundToInt().coerceIn(0, 99)
            val fbTag = if (throttle >= 0f) "F" else "B"
            val sVal = ((abs(steeringDeg) / maxSteerDeg) * 60f).roundToInt().coerceIn(0, 60)
            val lrTag = when {
                sVal == 0 -> "C"
                steeringDeg > 0f -> "R"
                else -> "L"
            }

            val steerDir = when {
                abs(steeringDeg) < 1f -> "C"
                steeringDeg > 0f -> "R"
                else -> "L"
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(currentTheme.bgStart, currentTheme.bgEnd)))
            ) {
                if (customBgBitmap != null) {
                    Image(
                        bitmap = customBgBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.25f))
                    )
                }

                if (showSettings) {
                    SimpleSettingsPage(
                        themeId = themeId,
                        hasCustomPhoto = customBgUri != null,
                        txDelayMs = txDelayMs,
                        autoCenter = autoCenter,
                        autoReconnect = autoReconnect,
                        onSelectTheme = { id ->
                            themeId = id
                            customBgUri = null
                            prefs.edit().putString("theme_id", id).remove("bg_uri").apply()
                        },
                        onPickPhoto = { pickImageLauncher.launch("image/*") },
                        onRemovePhoto = {
                            customBgUri = null
                            prefs.edit().remove("bg_uri").apply()
                        },
                        onTxDelayChange = { txDelayMs = it },
                        onAutoCenterChange = { autoCenter = it },
                        onAutoReconnectChange = { autoReconnect = it },
                        onSaveAndClose = {
                            prefs.edit()
                                .putLong("tx_delay", txDelayMs)
                                .putBoolean("auto_center", autoCenter)
                                .putBoolean("auto_reconnect", autoReconnect)
                                .putString("theme_id", themeId)
                                .apply()
                            showSettings = false
                        }
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .systemBarsPadding()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .width(128.dp)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xFF1A2533).copy(alpha = 0.72f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                                .padding(vertical = 12.dp, horizontal = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(bottom = 10.dp)
                            ) {
                                MetalToggleSwitch(
                                    checked = powerEnabled,
                                    onCheckedChange = {
                                        powerEnabled = it
                                        if (!it) {
                                            throttle = 0f
                                            sendPacket("S")
                                        }
                                    }
                                )
                                Column {
                                    Text("POWER", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    Text("ENABLE", color = Color.White.copy(alpha = 0.8f), fontSize = 10.sp)
                                }
                            }

                            MetalThrottleSlider(
                                value = throttle,
                                onValueChange = { if (powerEnabled) throttle = it },
                                accentColor = currentTheme.accent,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            )
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(22.dp))
                                .background(Color(0xFF1A2533).copy(alpha = 0.70f))
                                .border(1.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(22.dp))
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    val badgeColor = if (connectedState) Color(0xFF22C55E) else Color(0xFFEF4444)
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(badgeColor.copy(alpha = 0.16f))
                                            .border(1.5.dp, badgeColor, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Default.Bluetooth, contentDescription = null, tint = badgeColor, modifier = Modifier.size(16.dp))
                                        Text(statusState, color = badgeColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    }
                                    Text(
                                        text = "$connectedDeviceName (Paired)",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 18.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF0B131E).copy(alpha = 0.85f))
                                        .border(1.dp, currentTheme.accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "LIVE: $fbTag${fVal.toString().padStart(2, '0')}  |  $lrTag${sVal.toString().padStart(2, '0')}",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = if (connectedState) "TX ON" else "PREVIEW",
                                        color = if (connectedState) Color(0xFF22C55E) else Color(0xFFFBBF24),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
                                    .clickable {
                                        btEnabled = isBluetoothEnabled()
                                        if (btEnabled && hasBtConnectPermission()) {
                                            pairedDevices = readPairedDevices()
                                        }
                                        showDevicePicker = true
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, tint = currentTheme.accent, modifier = Modifier.size(30.dp))
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Bluetooth / Paired Devices", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    val namesSummary = when {
                                        !btEnabled -> "Tap to enable Bluetooth"
                                        !hasBtConnectPermission() -> "Grant Bluetooth permission"
                                        pairedDevices.isEmpty() -> "No paired devices found"
                                        else -> pairedDevices.take(3).joinToString(" • ") { it.name }
                                    }
                                    Text(
                                        text = "PAIRED DEVICES:\n$namesSummary",
                                        color = Color.White.copy(alpha = 0.72f),
                                        fontSize = 11.sp,
                                        lineHeight = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color.White.copy(alpha = 0.6f))
                            }

                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("STEER: $steerDir", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("TX: $lastPacket", color = Color.White.copy(alpha = 0.9f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        btEnabled = isBluetoothEnabled()
                                        if (!btEnabled) {
                                            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                        } else if (!hasBtConnectPermission()) {
                                            ensureBtPermissions { granted ->
                                                if (granted) {
                                                    pairedDevices = readPairedDevices()
                                                    showDevicePicker = true
                                                }
                                            }
                                        } else {
                                            pairedDevices = readPairedDevices()
                                            showDevicePicker = true
                                        }
                                    },
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5B50C6)),
                                    modifier = Modifier.weight(1.1f).height(46.dp)
                                ) {
                                    Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("CONNECT", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }

                                Button(
                                    onClick = {
                                        throttle = 0f
                                        steeringDeg = 0f
                                        sendPacket("S")
                                        disconnect()
                                        statusState = "Disconnected"
                                        connectedState = false
                                    },
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                                    modifier = Modifier.weight(0.85f).height(46.dp)
                                ) {
                                    Text("STOP", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1.1f)
                                        .height(46.dp)
                                        .shadow(6.dp, RoundedCornerShape(50))
                                        .clip(RoundedCornerShape(50))
                                        .background(MetalVerticalBrush)
                                        .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(50))
                                        .clickable { showSettings = true },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Settings, contentDescription = null, tint = Color(0xFF1F2937), modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("SETTINGS", color = Color(0xFF111827), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }
                        }

                        MetalSteeringWheel(
                            angleDeg = steeringDeg,
                            maxAngleDeg = maxSteerDeg,
                            autoCenter = autoCenter,
                            onAngleChange = { if (powerEnabled) steeringDeg = it.coerceIn(-maxSteerDeg, maxSteerDeg) },
                            modifier = Modifier.size(236.dp)
                        )
                    }
                }
            }

            if (showDevicePicker) {
                val pickerScroll = rememberScrollState()
                ModalBottomSheet(
                    onDismissRequest = { showDevicePicker = false },
                    containerColor = Color(0xFF16202D),
                    contentColor = Color.White
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(pickerScroll)
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Paired Bluetooth Devices", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            TextButton(onClick = {
                                btEnabled = isBluetoothEnabled()
                                if (btEnabled && hasBtConnectPermission()) {
                                    pairedDevices = readPairedDevices()
                                }
                            }) {
                                Text("Refresh")
                            }
                        }

                        if (!btEnabled) {
                            Text("Bluetooth is OFF. Turn it on to see paired devices.")
                            Button(onClick = {
                                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                            }) {
                                Text("Turn On Bluetooth")
                            }
                        } else if (!hasBtConnectPermission()) {
                            Text("Bluetooth permission is needed to list paired devices.")
                            Button(onClick = {
                                ensureBtPermissions { granted ->
                                    if (granted) pairedDevices = readPairedDevices()
                                }
                            }) {
                                Text("Allow Bluetooth")
                            }
                        } else if (pairedDevices.isEmpty()) {
                            Text("No paired devices found. Pair your ESP32 in phone Bluetooth settings.")
                        } else {
                            pairedDevices.forEach { dev ->
                                val isSel = dev.address == selectedAddress
                                Button(
                                    onClick = {
                                        selectedAddress = dev.address
                                        connectedDeviceName = dev.name
                                        showDevicePicker = false
                                        connectToAddress(dev.address, prefs)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isSel) Color(0xFF2563EB) else Color(0xFF2A3647)
                                    )
                                ) {
                                    Text(if (isSel) "✓ ${dev.name} (${dev.address})" else "${dev.name} (${dev.address})")
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }

    private fun hasBtConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun ensureBtPermissions(onResult: (Boolean) -> Unit) {
        val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.BLUETOOTH)
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) {
            onResult(true)
        } else {
            onPermissionsResultCallback = onResult
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun isBluetoothEnabled(): Boolean {
        return try {
            getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun readPairedDevices(): List<PairedBtDevice> {
        if (!hasBtConnectPermission()) return emptyList()
        return try {
            val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
            if (!adapter.isEnabled) return emptyList()
            adapter.bondedDevices
                ?.map { PairedBtDevice(it.name ?: "Unknown", it.address) }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToAddress(address: String, prefs: android.content.SharedPreferences) {
        if (!hasBtConnectPermission()) return
        scope.launch {
            withContext(Dispatchers.Main) {
                statusState = "Connecting..."
                connectedState = false
            }
            try {
                disconnect()
                val adapter = getSystemService(BluetoothManager::class.java)?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    withContext(Dispatchers.Main) { statusState = "BT Off" }
                    return@launch
                }
                val device = adapter.getRemoteDevice(address)
                val btSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                adapter.cancelDiscovery()
                btSocket.connect()

                socket = btSocket
                outputStream = btSocket.outputStream
                prefs.edit().putString("last_bt_address", address).apply()

                withContext(Dispatchers.Main) {
                    connectedDeviceName = device.name ?: "ESP32"
                    connectedState = true
                    statusState = "Connected"
                }
            } catch (_: Exception) {
                disconnect()
                withContext(Dispatchers.Main) {
                    connectedState = false
                    statusState = "Disconnected"
                }
            }
        }
    }

    private fun sendPacket(packet: String) {
        scope.launch {
            try {
                outputStream?.write(packet.toByteArray(Charsets.US_ASCII))
                outputStream?.flush()
            } catch (_: Exception) {
                disconnect()
                withContext(Dispatchers.Main) {
                    connectedState = false
                    statusState = "Disconnected"
                }
            }
        }
    }

    private fun disconnect() {
        try { outputStream?.close() } catch (_: Exception) {}
        try { socket?.close() } catch (_: Exception) {}
        outputStream = null
        socket = null
    }

    override fun onDestroy() {
        try { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        sendPacket("S")
        disconnect()
        scope.cancel()
        super.onDestroy()
    }
}

@Composable
private fun SimpleSettingsPage(
    themeId: String,
    hasCustomPhoto: Boolean,
    txDelayMs: Long,
    autoCenter: Boolean,
    autoReconnect: Boolean,
    onSelectTheme: (String) -> Unit,
    onPickPhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    onTxDelayChange: (Long) -> Unit,
    onAutoCenterChange: (Boolean) -> Unit,
    onAutoReconnectChange: (Boolean) -> Unit,
    onSaveAndClose: () -> Unit
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E1722).copy(alpha = 0.94f))
            .systemBarsPadding()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MetalVerticalBrush)
                        .clickable { onSaveAndClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color(0xFF111827))
                }
                Text("SETTINGS", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = onSaveAndClose,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
            ) {
                Text("SAVE", fontWeight = FontWeight.Bold)
            }
        }

        HorizontalDivider(color = Color.White.copy(alpha = 0.16f))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("Background", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BOAT_THEMES.forEach { t ->
                    FilterChip(
                        selected = t.id == themeId && !hasCustomPhoto,
                        onClick = { onSelectTheme(t.id) },
                        label = { Text(t.label) }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onPickPhoto,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.45f))
                ) {
                    Text("Custom Photo", color = Color.White)
                }
                if (hasCustomPhoto) {
                    OutlinedButton(
                        onClick = onRemovePhoto,
                        border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.7f))
                    ) {
                        Text("Remove Photo", color = Color(0xFFFCA5A5))
                    }
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.14f))

            Text("TX Delay: ${txDelayMs} ms", color = Color.White, fontSize = 15.sp)
            Slider(
                value = txDelayMs.toFloat(),
                onValueChange = {
                    val stepped = ((it / 10f).roundToInt().toLong() * 10L).coerceIn(40L, 250L)
                    onTxDelayChange(stepped)
                },
                valueRange = 40f..250f
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Auto-Center", color = Color.White, fontSize = 15.sp)
                Switch(checked = autoCenter, onCheckedChange = onAutoCenterChange)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Auto-Reconnect", color = Color.White, fontSize = 15.sp)
                Switch(checked = autoReconnect, onCheckedChange = onAutoReconnectChange)
            }
        }
    }
}

private fun applyExpo(raw: Float, expo: Float = 1.3f): Float {
    val c = raw.coerceIn(-1f, 1f)
    val mag = abs(c).toDouble().pow(expo.toDouble()).toFloat()
    return if (c >= 0f) mag else -mag
}

private fun buildPacket(throttle: Float, steeringDeg: Float, maxSteerDeg: Float = 60f): String {
    val tMag = (abs(throttle) * 99f).roundToInt().coerceIn(0, 99)
    val sMag = ((abs(steeringDeg) / maxSteerDeg.coerceAtLeast(1f)) * 60f).roundToInt().coerceIn(0, 60)
    if (tMag == 0 && sMag == 0) return "S"
    val fb = if (throttle >= 0f) 'F' else 'B'
    val lr = if (steeringDeg >= 0f) 'R' else 'L'
    return "$fb${tMag.toString().padStart(2, '0')}$lr${sMag.toString().padStart(2, '0')}"
}

@Composable
private fun MetalToggleSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(MetalVerticalBrush)
            .border(1.dp, Color(0xFF4B5563), CircleShape)
            .clickable { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0xFF273445) else Color(0xFF1F2937))
                .border(1.5.dp, Color(0xFF9CA3AF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .offset(y = if (checked) (-6).dp else 6.dp)
                    .width(9.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(MetalHorizontalBrush)
            )
        }
    }
}

@Composable
private fun MetalThrottleSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = modifier
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val norm = 1f - (change.position.y / h) * 2f
                    onValueChange(norm.coerceIn(-1f, 1f))
                }
            }
    ) {
        val hPx = with(density) { maxHeight.toPx() }
        val knobY = ((1f - value) / 2f) * hPx

        Canvas(modifier = Modifier.fillMaxSize()) {
            val steps = 20
            for (i in 0..steps) {
                val y = (i / steps.toFloat()) * size.height
                val major = i % 5 == 0
                val len = if (major) 14.dp.toPx() else 7.dp.toPx()
                val strokeColor = if (major) accentColor.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.35f)
                drawLine(strokeColor, Offset(4.dp.toPx(), y), Offset(4.dp.toPx() + len, y), strokeWidth = if (major) 3f else 1.5f)
                drawLine(strokeColor, Offset(size.width - 4.dp.toPx() - len, y), Offset(size.width - 4.dp.toPx(), y), strokeWidth = if (major) 3f else 1.5f)
            }
        }

        Box(
            modifier = Modifier
                .width(14.dp)
                .fillMaxHeight()
                .align(Alignment.Center)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF0E1722))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(7.dp))
        )

        val fillHeight = (maxHeight - with(density) { knobY.toDp() }).coerceAtLeast(0.dp)
        Box(
            modifier = Modifier
                .width(8.dp)
                .height(fillHeight)
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(4.dp))
                .background(Brush.verticalGradient(listOf(accentColor, Color(0xFF2563EB))))
        )

        Box(
            modifier = Modifier
                .offset(y = with(density) { (knobY - 22.dp.toPx()).toDp() }.coerceIn(0.dp, (maxHeight - 44.dp).coerceAtLeast(0.dp)))
                .fillMaxWidth()
                .height(44.dp)
                .shadow(8.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(MetalVerticalBrush)
                .border(1.5.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${(value * 100).roundToInt()}%",
                color = Color(0xFF111827),
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
private fun MetalSteeringWheel(
    angleDeg: Float,
    maxAngleDeg: Float,
    autoCenter: Boolean,
    onAngleChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var isDragging by remember { mutableStateOf(false) }
    val latestAngle by rememberUpdatedState(angleDeg)
    val latestOnChange by rememberUpdatedState(onAngleChange)

    LaunchedEffect(isDragging, autoCenter) {
        if (!isDragging && autoCenter) {
            while (abs(latestAngle) > 0.8f) {
                latestOnChange(latestAngle * 0.72f)
                delay(16L)
            }
            latestOnChange(0f)
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(maxAngleDeg) {
                    var lastTouchAngleDeg: Float? = null
                    detectDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            val center = Offset(size.width / 2f, size.height / 2f)
                            lastTouchAngleDeg = Math.toDegrees(atan2((offset.y - center.y).toDouble(), (offset.x - center.x).toDouble())).toFloat()
                        },
                        onDragEnd = {
                            lastTouchAngleDeg = null
                            isDragging = false
                        },
                        onDragCancel = {
                            lastTouchAngleDeg = null
                            isDragging = false
                        }
                    ) { change, _ ->
                        change.consume()
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val curr = Math.toDegrees(atan2((change.position.y - center.y).toDouble(), (change.position.x - center.x).toDouble())).toFloat()
                        lastTouchAngleDeg?.let { prev ->
                            var delta = curr - prev
                            if (delta > 180f) delta -= 360f
                            if (delta < -180f) delta += 360f
                            latestOnChange((latestAngle + delta).coerceIn(-maxAngleDeg, maxAngleDeg))
                        }
                        lastTouchAngleDeg = curr
                    }
                }
        ) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val outerR = size.minDimension / 2f - 14f

            drawCircle(color = Color(0xFF101823).copy(alpha = 0.84f), radius = outerR - 16f, center = c)

            for (deg in -60..60 step 10) {
                val rad = (deg - 90) * PI / 180.0
                val major = deg % 30 == 0
                val rIn = outerR - if (major) 40f else 31f
                val rOut = outerR - 20f
                drawLine(
                    color = Color.White.copy(alpha = if (major) 0.9f else 0.45f),
                    start = Offset(c.x + (rIn * cos(rad)).toFloat(), c.y + (rIn * sin(rad)).toFloat()),
                    end = Offset(c.x + (rOut * cos(rad)).toFloat(), c.y + (rOut * sin(rad)).toFloat()),
                    strokeWidth = if (major) 4f else 2f
                )
            }

            drawCircle(
                brush = Brush.sweepGradient(
                    listOf(Color(0xFF475569), Color(0xFFF1F5F9), Color(0xFF64748B), Color(0xFFE2E8F0), Color(0xFF475569))
                ),
                radius = outerR,
                center = c,
                style = Stroke(width = 32f)
            )
            drawCircle(color = Color.Black.copy(alpha = 0.45f), radius = outerR + 16f, center = c, style = Stroke(2.5f))

            for (i in 0 until 8) {
                val rad = (i * 45.0) * PI / 180.0
                val rx = c.x + (outerR * cos(rad)).toFloat()
                val ry = c.y + (outerR * sin(rad)).toFloat()
                drawCircle(color = Color(0xFF1E293B), radius = 6.2f, center = Offset(rx, ry))
                drawCircle(color = Color(0xFFE2E8F0), radius = 3.2f, center = Offset(rx - 1.2f, ry - 1.2f))
            }

            val spokeAngles = listOf(angleDeg - 90f, angleDeg + 150f, angleDeg + 30f)
            spokeAngles.forEach { deg ->
                val rad = deg * PI / 180.0
                val end = Offset(c.x + ((outerR - 14f) * cos(rad)).toFloat(), c.y + ((outerR - 14f) * sin(rad)).toFloat())
                drawLine(brush = MetalVerticalBrush, start = c, end = end, strokeWidth = 34f, cap = StrokeCap.Butt)
                drawLine(color = Color(0xFF334155), start = c, end = end, strokeWidth = 4f)
            }

            val pRad = (angleDeg - 90f) * PI / 180.0
            val pEnd = Offset(c.x + ((outerR - 20f) * cos(pRad)).toFloat(), c.y + ((outerR - 20f) * sin(pRad)).toFloat())
            drawLine(color = Color.White, start = c, end = pEnd, strokeWidth = 6f, cap = StrokeCap.Round)

            drawCircle(brush = MetalVerticalBrush, radius = 40f, center = c)
            drawCircle(color = Color(0xFF334155), radius = 40f, center = c, style = Stroke(3.5f))
            drawCircle(color = Color(0xFF94A3B8), radius = 22f, center = c)
        }
    }
}
