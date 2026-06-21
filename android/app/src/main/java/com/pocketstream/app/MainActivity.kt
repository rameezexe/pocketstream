package com.pocketstream.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom

/**
 * PocketStream — one-tap LAN/hotspot media server.
 *
 * Pick a folder, tap Start, and any nearby PC or phone opens the printed link in its
 * browser — nothing to install there. A per-device token is baked into the link so only
 * someone with it can connect. The server runs in a foreground [StreamService] so it
 * survives screen-off. UI is Jetpack Compose (Material 3).
 */
class MainActivity : ComponentActivity() {

    private val port = 8080
    private lateinit var token: String
    private val prefs by lazy { getSharedPreferences("pocketstream", Context.MODE_PRIVATE) }

    // Compose-observable state, refreshed on resume / after actions.
    private val shareDir = mutableStateOf<String?>(null)
    private val running = mutableStateOf(false)
    private val hasAccess = mutableStateOf(false)
    private val ips = mutableStateOf<List<String>>(emptyList())
    private val folders = mutableStateOf<List<Pair<String, String>>>(emptyList())

    // Built-in folder browser. Walks real filesystem paths (allowed by All-Files-Access),
    // so it can reach ANY folder — no SAF "to protect your privacy" restrictions.
    private val browseOpen = mutableStateOf(false)
    private val browseDir = mutableStateOf<File?>(null)
    private val browseFolders = mutableStateOf<List<Pair<String, String>>>(emptyList())

    private val askNotif = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val askRead = registerForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        // Migrate older long random tokens to the friendly 6-digit access code.
        val saved = prefs.getString("token", null)
        token = if (saved != null && saved.length == 6 && saved.all { it.isDigit() }) saved
        else genToken().also { prefs.edit { putString("token", it) } }
        shareDir.value = prefs.getString("dir", null)

        setContent {
            MaterialTheme(colorScheme = PsColors) {
                HomeScreen(
                    running = running.value,
                    hasAccess = hasAccess.value,
                    shareDir = shareDir.value,
                    quickFolders = folders.value,
                    url = primaryUrl(),
                    extraIps = ips.value.drop(1),
                    token = token,
                    onGrantAccess = { requestStorageAccess() },
                    onPickFolder = { openBrowse() },
                    onQuickPick = { setDir(it) },
                    onToggle = { onToggle() },
                    onCopy = { copyLink() },
                    onOpen = { openInBrowser() },
                    browseOpen = browseOpen.value,
                    browsePath = browseDir.value?.absolutePath ?: "",
                    browseFolders = browseFolders.value,
                    browseCanUp = browseDir.value?.let { it.absolutePath != "/storage" && it.parentFile != null } ?: false,
                    onBrowseEnter = { browseEnter(it) },
                    onBrowseUp = { browseUp() },
                    onBrowsePick = { browsePickCurrent() },
                    onBrowseClose = { browseOpen.value = false },
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        refresh()
    }

    override fun onResume() { super.onResume(); refresh() }

    // --- state ---------------------------------------------------------------
    private fun refresh() {
        hasAccess.value = hasStorageAccess()
        running.value = StreamService.isRunning
        ips.value = lanIps()
        folders.value = if (hasAccess.value) quickFolders() else emptyList()
    }

    private fun setDir(path: String) {
        shareDir.value = path
        prefs.edit { putString("dir", path) }
        refresh()
    }

    private fun primaryUrl(): String? =
        ips.value.firstOrNull()?.let { "http://$it:$port/?t=$token" }

    // --- actions -------------------------------------------------------------
    private fun openBrowse() {
        if (!hasStorageAccess()) { requestStorageAccess(); return }
        browseDir.value = shareDir.value?.let { File(it) }?.takeIf { it.isDirectory }
            ?: Environment.getExternalStorageDirectory()
        refreshBrowse()
        browseOpen.value = true
    }
    private fun browseEnter(path: String) {
        val f = File(path)
        if (f.isDirectory) { browseDir.value = f; refreshBrowse() }
    }
    private fun browseUp() {
        val cur = browseDir.value ?: return
        if (cur.absolutePath == "/storage") return
        cur.parentFile?.let { browseDir.value = it; refreshBrowse() }
    }
    private fun browsePickCurrent() {
        browseDir.value?.let { setDir(it.absolutePath) }
        browseOpen.value = false
    }
    private fun refreshBrowse() {
        browseFolders.value = browseDir.value?.listFiles()
            ?.asSequence()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?.map { it.name to it.absolutePath }
            ?.toList() ?: emptyList()
    }

    private fun onToggle() {
        if (StreamService.isRunning) { stopServer(); return }
        if (!hasStorageAccess()) { requestStorageAccess(); return }
        val dir = shareDir.value ?: run { toast("Pick a folder to share first."); return }
        startServer(dir)
    }

    private fun startServer(dir: String) {
        val url = primaryUrl() ?: ""
        val intent = Intent(this, StreamService::class.java)
            .putExtra(StreamService.EXTRA_ROOT, dir)
            .putExtra(StreamService.EXTRA_PORT, port)
            .putExtra(StreamService.EXTRA_TOKEN, token)
            .putExtra(StreamService.EXTRA_URL, url)
        ContextCompat.startForegroundService(this, intent)
        running.value = true // optimistic; reconciled on resume
        ips.value = lanIps()
    }

    private fun stopServer() {
        stopService(Intent(this, StreamService::class.java))
        running.value = false
    }

    private fun copyLink() {
        val url = primaryUrl() ?: run { toast("No network — connect both devices to the same Wi-Fi/hotspot."); return }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("PocketStream link", url))
        toast("Link copied")
    }

    private fun openInBrowser() {
        val url = primaryUrl() ?: run { toast("No network detected."); return }
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { toast("No browser found.") }
    }

    // --- permissions ---------------------------------------------------------
    private fun hasStorageAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            toast("Turn on 'Allow access to manage all files' for PocketStream.")
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            askRead.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    // --- helpers -------------------------------------------------------------
    /** A short, friendly 6-digit access code — easy to read out or type on a laptop. */
    private fun genToken(): String = "%06d".format(SecureRandom().nextInt(1_000_000))

    /** Common media folders that actually exist — one-tap alternatives to browsing. */
    private fun quickFolders(): List<Pair<String, String>> {
        val root = Environment.getExternalStorageDirectory()
        val cands = listOf(
            "Camera" to File(root, "DCIM"),
            "Movies" to File(root, "Movies"),
            "Downloads" to File(root, "Download"),
            "Pictures" to File(root, "Pictures"),
            "Music" to File(root, "Music"),
            "Whole phone" to root,
        )
        return cands.filter { it.second.isDirectory }.map { it.first to it.second.absolutePath }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    /** IPv4 addresses, hotspot ranges first. */
    private fun lanIps(): List<String> {
        val out = mutableListOf<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) out.add(addr.hostAddress ?: continue)
                }
            }
        } catch (e: Exception) { /* ignore */ }
        return out.sortedBy {
            when {
                it.startsWith("192.168.43.") || it.startsWith("192.168.49.") -> 0
                it.startsWith("10.") -> 1
                it.startsWith("192.168.") -> 2
                it.startsWith("172.") -> 3
                else -> 9
            }
        }
    }
}

// ===========================================================================
//  Theme
// ===========================================================================
private val Bg = Color(0xFF0B0B12)
private val BgTop = Color(0xFF15121F)
private val CardBg = Color(0xFF17161F)
private val CardBg2 = Color(0xFF1E1C29)
private val Line = Color(0xFF2A2838)
private val TextPri = Color(0xFFF3F2F8)
private val TextSec = Color(0xFF9B98AC)
private val Brand1 = Color(0xFF7C6CF6)
private val Brand2 = Color(0xFFB05CF2)
private val LiveGrn = Color(0xFF34D399)
private val Danger = Color(0xFFF4717A)

private val BrandBrush = Brush.horizontalGradient(listOf(Brand1, Brand2))

private val PsColors = darkColorScheme(
    primary = Brand1,
    onPrimary = Color.White,
    background = Bg,
    onBackground = TextPri,
    surface = CardBg,
    onSurface = TextPri,
)

// ===========================================================================
//  Screen
// ===========================================================================
@Composable
private fun HomeScreen(
    running: Boolean,
    hasAccess: Boolean,
    shareDir: String?,
    quickFolders: List<Pair<String, String>>,
    url: String?,
    extraIps: List<String>,
    token: String,
    onGrantAccess: () -> Unit,
    onPickFolder: () -> Unit,
    onQuickPick: (String) -> Unit,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
    browseOpen: Boolean,
    browsePath: String,
    browseFolders: List<Pair<String, String>>,
    browseCanUp: Boolean,
    onBrowseEnter: (String) -> Unit,
    onBrowseUp: () -> Unit,
    onBrowsePick: () -> Unit,
    onBrowseClose: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(BgTop, Bg, Bg)))
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(horizontal = 20.dp)
                .padding(top = 16.dp, bottom = 32.dp)
        ) {
            Header(running)
            Spacer(Modifier.height(22.dp))

            AnimatedVisibility(visible = running) {
                LiveCard(url = url, code = token, extraIps = extraIps, shareDir = shareDir,
                    onCopy = onCopy, onOpen = onOpen, onStop = onToggle)
            }
            AnimatedVisibility(visible = !running) {
                SetupFlow(
                    hasAccess = hasAccess, shareDir = shareDir, quickFolders = quickFolders,
                    onGrantAccess = onGrantAccess, onPickFolder = onPickFolder,
                    onQuickPick = onQuickPick, onStart = onToggle,
                )
            }

            Spacer(Modifier.height(24.dp))
            Footer()
        }

        // Built-in folder browser overlays everything when open.
        if (browseOpen) {
            BackHandler { onBrowseClose() }
            FolderBrowser(
                path = browsePath,
                folders = browseFolders,
                canUp = browseCanUp,
                onEnter = onBrowseEnter,
                onUp = onBrowseUp,
                onPick = onBrowsePick,
                onClose = onBrowseClose,
            )
        }
    }
}

@Composable
private fun Header(running: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(BrandBrush),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.Rounded.Bolt, null, tint = Color.White, modifier = Modifier.size(26.dp)) }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text("PocketStream", color = TextPri, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Private media server in your pocket", color = TextSec, fontSize = 13.sp)
        }
        StatusPill(running)
    }
}

@Composable
private fun StatusPill(running: Boolean) {
    val dot = if (running) LiveGrn else TextSec
    val label = if (running) "LIVE" else "OFFLINE"
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (running) LiveGrn.copy(alpha = 0.14f) else CardBg2)
            .border(1.dp, if (running) LiveGrn.copy(alpha = 0.4f) else Line, CircleShape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (running) PulsingDot(dot) else Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
        Spacer(Modifier.width(7.dp))
        Text(label, color = if (running) LiveGrn else TextSec, fontSize = 11.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}

@Composable
private fun PulsingDot(color: Color) {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a"
    )
    Box(Modifier.size(8.dp).clip(CircleShape).background(color).alpha(a))
}

// --- setup (not running) ----------------------------------------------------
@Composable
private fun SetupFlow(
    hasAccess: Boolean,
    shareDir: String?,
    quickFolders: List<Pair<String, String>>,
    onGrantAccess: () -> Unit,
    onPickFolder: () -> Unit,
    onQuickPick: (String) -> Unit,
    onStart: () -> Unit,
) {
    Column {
        // Step 1 — file access
        Card {
            StepRow(num = "1", title = "Allow file access", done = hasAccess)
            if (hasAccess) {
                Text("PocketStream can read your media.", color = TextSec, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp))
            } else {
                Text("Needed so the server can read the folder you pick. Nothing leaves your phone — it only serves the one folder you choose.",
                    color = TextSec, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(14.dp))
                SoftButton("Grant access", Icons.Rounded.Lock, onGrantAccess, fill = true)
            }
        }
        Spacer(Modifier.height(14.dp))

        // Step 2 — choose folder
        Card {
            StepRow(num = "2", title = "Choose a folder to share", done = shareDir != null)
            if (!hasAccess) {
                Text("Grant access above first.", color = TextSec, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp))
            } else {
                if (shareDir != null) {
                    Spacer(Modifier.height(10.dp))
                    FolderPill(shareDir)
                }
                Spacer(Modifier.height(12.dp))
                Text("Quick pick", color = TextSec, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                ChipFlow(quickFolders, onQuickPick)
                Spacer(Modifier.height(12.dp))
                SoftButton("Browse all folders", Icons.Rounded.FolderOpen, onPickFolder, fill = true)
                Spacer(Modifier.height(7.dp))
                Text("Browse to any folder on your phone — no restrictions.",
                    color = TextSec, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(20.dp))

        // Primary CTA
        val ready = hasAccess && shareDir != null
        GradientButton(
            text = if (ready) "Start sharing" else "Finish the steps above",
            icon = Icons.Rounded.PlayArrow,
            enabled = ready,
            onClick = onStart,
        )
    }
}

// --- live -------------------------------------------------------------------
@Composable
private fun LiveCard(
    url: String?,
    code: String,
    extraIps: List<String>,
    shareDir: String?,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
    onStop: () -> Unit,
) {
    Column {
        Card(border = LiveGrn.copy(alpha = 0.35f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Wifi, null, tint = LiveGrn, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text("You're live", color = TextPri, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(4.dp))
            Text("On the other device (same Wi-Fi or this phone's hotspot): open the link, or go to the address and enter this code.",
                color = TextSec, fontSize = 13.sp)

            Spacer(Modifier.height(16.dp))
            if (url != null) {
                // Access code highlight — easy to read out or type on a laptop.
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Brush.horizontalGradient(listOf(Brand1.copy(alpha = 0.20f), Brand2.copy(alpha = 0.20f))))
                        .border(1.dp, Brand2.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("ACCESS CODE", color = TextSec, fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                        Text(code, color = TextPri, fontSize = 30.sp, fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace, letterSpacing = 6.sp)
                    }
                    Icon(Icons.Rounded.Lock, null, tint = Brand2, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.height(12.dp))
                // Link box
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(Bg).border(1.dp, Line, RoundedCornerShape(14.dp))
                        .padding(14.dp)
                ) {
                    SelectionContainer {
                        Text(url, color = Brand2, fontSize = 15.sp,
                            fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row {
                    SoftButton("Copy link", Icons.Rounded.ContentCopy, onCopy, Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    SoftButton("Open", Icons.AutoMirrored.Rounded.OpenInNew, onOpen, Modifier.weight(1f))
                }

                if (extraIps.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Other addresses: " + extraIps.joinToString("  ") { "$it:8080" },
                        color = TextSec, fontSize = 11.sp)
                }

                Spacer(Modifier.height(18.dp))
                QrBlock(url)
            } else {
                NoNetworkNote()
            }

            if (shareDir != null) {
                Spacer(Modifier.height(16.dp))
                FolderPill(shareDir)
            }
        }
        Spacer(Modifier.height(18.dp))
        OutlineButton("Stop sharing", Icons.Rounded.Stop, Danger, onStop)
    }
}

@Composable
private fun QrBlock(url: String) {
    val bmp = remember(url) { qrBitmap(url, 440) }
    if (bmp != null) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text("Or scan with a phone camera", color = TextSec, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier.clip(RoundedCornerShape(18.dp)).background(Color.White).padding(14.dp)
            ) {
                Image(bmp.asImageBitmap(), contentDescription = "QR code for the link",
                    modifier = Modifier.size(190.dp))
            }
        }
    }
}

@Composable
private fun NoNetworkNote() {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(Danger.copy(alpha = 0.12f)).border(1.dp, Danger.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.WifiOff, null, tint = Danger, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text("No network detected. Turn on this phone's hotspot, or join the same Wi-Fi as the other device.",
            color = TextPri, fontSize = 13.sp)
    }
}

// ===========================================================================
//  Reusable pieces
// ===========================================================================
@Composable
private fun Card(border: Color = Line, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(CardBg)
            .border(1.dp, border, RoundedCornerShape(22.dp)).padding(18.dp)
    ) { content() }
}

@Composable
private fun StepRow(num: String, title: String, done: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (done) {
            Icon(Icons.Rounded.CheckCircle, null, tint = LiveGrn, modifier = Modifier.size(26.dp))
        } else {
            Box(
                Modifier.size(26.dp).clip(CircleShape).background(CardBg2).border(1.dp, Line, CircleShape),
                contentAlignment = Alignment.Center
            ) { Text(num, color = TextSec, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        }
        Spacer(Modifier.width(12.dp))
        Text(title, color = TextPri, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun FolderPill(path: String) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardBg2).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Folder, null, tint = Brand2, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(prettyPath(path), color = TextPri, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Simple wrapping chip row (avoids extra deps). */
@Composable
private fun ChipFlow(items: List<Pair<String, String>>, onPick: (String) -> Unit) {
    if (items.isEmpty()) {
        Text("No common folders found — use Browse.", color = TextSec, fontSize = 12.sp)
        return
    }
    Column {
        var i = 0
        while (i < items.size) {
            Row {
                val a = items[i]
                Chip(a.first, iconFor(a.first), Modifier.weight(1f)) { onPick(a.second) }
                if (i + 1 < items.size) {
                    Spacer(Modifier.width(10.dp))
                    val b = items[i + 1]
                    Chip(b.first, iconFor(b.first), Modifier.weight(1f)) { onPick(b.second) }
                } else {
                    Spacer(Modifier.width(10.dp)); Spacer(Modifier.weight(1f))
                }
            }
            if (i + 2 < items.size) Spacer(Modifier.height(10.dp))
            i += 2
        }
    }
}

@Composable
private fun Chip(label: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(CardBg2)
            .border(1.dp, Line, RoundedCornerShape(12.dp)).clickable { onClick() }
            .padding(vertical = 11.dp, horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = TextSec, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, color = TextPri, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GradientButton(text: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp))
            .background(if (enabled) BrandBrush else Brush.horizontalGradient(listOf(CardBg2, CardBg2)))
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .alpha(if (enabled) 1f else 0.6f),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = if (enabled) Color.White else TextSec, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(text, color = if (enabled) Color.White else TextSec, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SoftButton(text: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier = Modifier, fill: Boolean = false) {
    val m = (if (fill) modifier.fillMaxWidth() else modifier)
    Row(
        m.height(48.dp).clip(RoundedCornerShape(14.dp)).background(CardBg2)
            .border(1.dp, Line, RoundedCornerShape(14.dp)).clickable { onClick() }
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = TextPri, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(9.dp))
        Text(text, color = TextPri, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun OutlineButton(text: String, icon: ImageVector, tint: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(15.dp))
            .border(BorderStroke(1.dp, tint.copy(alpha = 0.5f)), RoundedCornerShape(15.dp))
            .clickable { onClick() },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(9.dp))
        Text(text, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Footer() {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardBg.copy(alpha = 0.5f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.PhoneAndroid, null, tint = TextSec, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text("Your phone becomes a tiny private server. The link only works for devices on the same network that have it.",
            color = TextSec, fontSize = 12.sp)
    }
}

// ===========================================================================
//  Built-in folder browser (real paths; no SAF restrictions)
// ===========================================================================
@Composable
private fun FolderBrowser(
    path: String,
    folders: List<Pair<String, String>>,
    canUp: Boolean,
    onEnter: (String) -> Unit,
    onUp: () -> Unit,
    onPick: () -> Unit,
    onClose: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Bg).windowInsetsPadding(WindowInsets.systemBars)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Choose any folder", color = TextPri, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(prettyPath(path), color = TextSec, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(CardBg2).clickable { onClose() },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Rounded.Close, "Close", tint = TextPri, modifier = Modifier.size(20.dp)) }
            }
            Spacer(Modifier.height(14.dp))
            if (canUp) {
                BrowseRow("..", Icons.Rounded.ArrowUpward, isUp = true) { onUp() }
                Spacer(Modifier.height(8.dp))
            }
            LazyColumn(Modifier.weight(1f)) {
                items(folders) { (name, p) ->
                    BrowseRow(name, Icons.Rounded.Folder) { onEnter(p) }
                    Spacer(Modifier.height(8.dp))
                }
                if (folders.isEmpty()) {
                    item {
                        Text("No subfolders here — tap \"Use this folder\" to share this one.",
                            color = TextSec, fontSize = 13.sp, modifier = Modifier.padding(vertical = 18.dp))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            GradientButton("Use this folder", Icons.Rounded.Check, enabled = true, onClick = onPick)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BrowseRow(title: String, icon: ImageVector, isUp: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardBg)
            .border(1.dp, Line, RoundedCornerShape(14.dp)).clickable { onClick() }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = if (isUp) TextSec else Brand2, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(title, color = TextPri, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (!isUp) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = TextSec, modifier = Modifier.size(20.dp))
    }
}

// ===========================================================================
//  helpers (non-composable)
// ===========================================================================
private fun iconFor(label: String): ImageVector = when (label) {
    "Camera", "Pictures" -> Icons.Rounded.PhotoLibrary
    "Movies" -> Icons.Rounded.Movie
    "Downloads" -> Icons.Rounded.Download
    "Whole phone" -> Icons.Rounded.PhoneAndroid
    else -> Icons.Rounded.Folder
}

private fun prettyPath(path: String): String =
    path.replace("/storage/emulated/0", "Internal storage").replace("/storage/self/primary", "Internal storage")

private fun qrBitmap(text: String, size: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size)
    for (y in 0 until size) {
        val o = y * size
        for (x in 0 until size) px[o + x] = if (matrix[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    }
    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, size, 0, 0, size, size) }
} catch (e: Exception) { null }
