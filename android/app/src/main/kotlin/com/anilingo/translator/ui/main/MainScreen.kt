package com.anilingo.translator.ui.main

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.RectF
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anilingo.translator.engine.MobileReleaseInfo
import com.anilingo.translator.engine.MobileTranslator
import com.anilingo.translator.engine.MobileUpdater
import com.anilingo.translator.model.AppStateBus
import com.anilingo.translator.model.MOBILE_LYRICS_PRESETS
import com.anilingo.translator.overlay.LyricsCanvasView
import com.anilingo.translator.ui.theme.QingYiAmber
import com.anilingo.translator.ui.theme.QingYiAmberSoft
import com.anilingo.translator.ui.theme.QingYiBlue
import com.anilingo.translator.ui.theme.QingYiBlueBorder
import com.anilingo.translator.ui.theme.QingYiBlueDark
import com.anilingo.translator.ui.theme.QingYiBlueSoft
import com.anilingo.translator.ui.theme.QingYiBorder
import com.anilingo.translator.ui.theme.QingYiCanvas
import com.anilingo.translator.ui.theme.QingYiGreen
import com.anilingo.translator.ui.theme.QingYiGreenSoft
import com.anilingo.translator.ui.theme.QingYiInkBody
import com.anilingo.translator.ui.theme.QingYiInkMuted
import com.anilingo.translator.ui.theme.QingYiInkPrimary
import com.anilingo.translator.ui.theme.QingYiRed
import com.anilingo.translator.ui.theme.QingYiRedBorder
import com.anilingo.translator.ui.theme.QingYiRedSoft
import com.anilingo.translator.ui.theme.QingYiSurface
import com.anilingo.translator.ui.theme.QingYiSurfaceSubtle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun copyTextWithToast(ctx: Context, text: String, tip: String = "已复制到剪贴板") {
    if (text.isBlank()) return
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("QingYi", text))
    Toast.makeText(ctx, tip, Toast.LENGTH_SHORT).show()
}

@Composable
fun AniLingoMainScreen(
    onToggleOverlay: () -> Unit,
    onPickRegion: () -> Unit,
    onToggleLiveScreen: () -> Unit,
    onStartSnip: () -> Unit,
    onToggleAudio: () -> Unit,
    onResetOverlayPosition: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestAudioPermission: () -> Unit,
) {
    val ctx = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val statusText by AppStateBus.statusText.collectAsState()
    val overlayRunning by AppStateBus.overlayRunning.collectAsState()
    val liveScreen by AppStateBus.liveScreenActive.collectAsState()
    val liveAudio by AppStateBus.liveAudioActive.collectAsState()
    val installedVer = remember { MobileUpdater.getInstalledVersion(ctx) }
    var availableRelease by remember { mutableStateOf<MobileReleaseInfo?>(null) }

    // Silent background update check once at launch
    LaunchedEffect(Unit) {
        runCatching {
            val info = MobileUpdater.fetchLatestRelease()
            if (MobileUpdater.isNewer(info.version, installedVer)) {
                availableRelease = info
            }
        }
    }

    Scaffold(
        containerColor = QingYiCanvas,
        topBar = {
            Surface(
                color = QingYiSurface,
                shadowElevation = 0.dp,
            ) {
                Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(
                                    Brush.linearGradient(listOf(Color(0xFF3B82F6), QingYiBlue))
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("译", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("轻译", color = QingYiInkPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "v$installedVer",
                                    color = QingYiInkMuted,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(QingYiSurfaceSubtle)
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }

                        // Compact live runtime status pill
                        val isActive = liveScreen || liveAudio || overlayRunning
                        val pillBg = when {
                            liveScreen || liveAudio -> QingYiGreenSoft
                            overlayRunning -> QingYiBlueSoft
                            else -> QingYiSurfaceSubtle
                        }
                        val pillFg = when {
                            liveScreen || liveAudio -> QingYiGreen
                            overlayRunning -> QingYiBlue
                            else -> QingYiInkMuted
                        }
                        val pillLabel = when {
                            liveScreen -> "实时盯屏中"
                            liveAudio -> "语音听译中"
                            overlayRunning -> "悬浮窗已开启"
                            else -> statusText.take(10).ifBlank { "就绪" }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(pillBg)
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isActive) pillFg else Color(0xFF94A3B8))
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = pillLabel,
                                color = pillFg,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    HorizontalDivider(color = QingYiBorder, thickness = 1.dp)
                }
            }
        },
        bottomBar = {
            QingYiBottomNavBar(
                selectedTab = selectedTab,
                hasUpdateBadge = availableRelease != null,
                onSelect = { selectedTab = it }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            when (selectedTab) {
                0 -> DashboardTab(
                    onToggleOverlay = onToggleOverlay,
                    onPickRegion = onPickRegion,
                    onToggleLiveScreen = onToggleLiveScreen,
                    onStartSnip = onStartSnip,
                    onToggleAudio = onToggleAudio,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestAudioPermission = onRequestAudioPermission,
                    onOpenUpdateTab = { selectedTab = 3 },
                    availableRelease = availableRelease,
                )
                1 -> LyricsStyleTab(onResetOverlayPosition = onResetOverlayPosition)
                2 -> EditAndGlossaryTab()
                3 -> EngineSettingsTab(
                    initialAvailableRelease = availableRelease,
                    onReleaseUpdated = { availableRelease = it }
                )
            }
        }
    }
}

@Composable
private fun QingYiBottomNavBar(
    selectedTab: Int,
    hasUpdateBadge: Boolean,
    onSelect: (Int) -> Unit,
) {
    val tabs = listOf("实时翻译", "字幕外观", "词表记录", "偏好设置")
    Surface(color = QingYiSurface, shadowElevation = 0.dp) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = QingYiBorder, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                tabs.forEachIndexed { idx, label ->
                    val selected = selectedTab == idx
                    val tint = if (selected) QingYiBlue else QingYiInkMuted
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(idx) }
                            .padding(vertical = 4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) QingYiBlueSoft else Color.Transparent)
                                .padding(horizontal = 16.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            NavGlyphIcon(tabIndex = idx, color = tint, modifier = Modifier.size(19.dp))
                            if (idx == 3 && hasUpdateBadge) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(QingYiRed)
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = label,
                            color = tint,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

/** Pure geometric Compose Canvas navigation glyphs (crisp, zero emojis). */
@Composable
private fun NavGlyphIcon(tabIndex: Int, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round)
        val w = size.width
        val h = size.height
        when (tabIndex) {
            0 -> {
                // Screen / live translate viewfinder
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.1f, h * 0.16f),
                    size = Size(w * 0.8f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke
                )
                drawLine(color, Offset(w * 0.3f, h * 0.44f), Offset(w * 0.7f, h * 0.44f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.34f, h * 0.86f), Offset(w * 0.66f, h * 0.86f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            1 -> {
                // Subtitle style / typography badge
                drawRoundRect(
                    color = color,
                    topLeft = Offset(w * 0.12f, h * 0.18f),
                    size = Size(w * 0.76f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
                    style = stroke
                )
                drawLine(color, Offset(w * 0.28f, h * 0.44f), Offset(w * 0.72f, h * 0.44f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.36f, h * 0.64f), Offset(w * 0.64f, h * 0.64f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            2 -> {
                // Glossary & history list
                drawLine(color, Offset(w * 0.16f, h * 0.26f), Offset(w * 0.84f, h * 0.26f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.74f, h * 0.50f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(w * 0.16f, h * 0.74f), Offset(w * 0.60f, h * 0.74f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            else -> {
                // Settings sliders
                drawLine(color, Offset(w * 0.14f, h * 0.30f), Offset(w * 0.86f, h * 0.30f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(color = color, radius = w * 0.11f, center = Offset(w * 0.36f, h * 0.30f))
                drawLine(color, Offset(w * 0.14f, h * 0.70f), Offset(w * 0.86f, h * 0.70f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(color = color, radius = w * 0.11f, center = Offset(w * 0.64f, h * 0.70f))
            }
        }
    }
}

@Composable
private fun StudioCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = QingYiSurface),
        border = BorderStroke(1.dp, QingYiBorder),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun PillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) QingYiBlueSoft else QingYiSurfaceSubtle)
            .border(
                width = 1.dp,
                color = if (selected) QingYiBlueBorder else QingYiBorder,
                shape = RoundedCornerShape(9.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) QingYiBlueDark else QingYiInkBody,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun SegmentedBar(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(11.dp))
            .background(QingYiSurfaceSubtle)
            .border(1.dp, QingYiBorder, RoundedCornerShape(11.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { (key, label) ->
            val sel = key == selectedKey
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) QingYiSurface else Color.Transparent)
                    .border(
                        width = if (sel) 1.dp else 0.dp,
                        color = if (sel) QingYiBlueBorder else Color.Transparent,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable { onSelect(key) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (sel) QingYiBlue else QingYiInkMuted,
                    fontSize = 12.5.sp,
                    fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, color = QingYiInkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = QingYiInkMuted, fontSize = 11.5.sp)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = QingYiBlue,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = Color(0xFFCBD5E1),
                uncheckedBorderColor = Color.Transparent,
            )
        )
    }
}

@Composable
private fun ActionTile(
    title: String,
    caption: String,
    active: Boolean,
    primaryAccent: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = when {
        active -> QingYiRedSoft
        primaryAccent -> QingYiBlueSoft
        else -> QingYiSurfaceSubtle
    }
    val border = when {
        active -> QingYiRedBorder
        primaryAccent -> QingYiBlueBorder
        else -> QingYiBorder
    }
    val titleCol = when {
        active -> QingYiRed
        primaryAccent -> QingYiBlueDark
        else -> QingYiInkPrimary
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(title, color = titleCol, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(caption, color = if (active) QingYiRed.copy(alpha = 0.8f) else QingYiInkMuted, fontSize = 11.5.sp, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DashboardTab(
    onToggleOverlay: () -> Unit,
    onPickRegion: () -> Unit,
    onToggleLiveScreen: () -> Unit,
    onStartSnip: () -> Unit,
    onToggleAudio: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onOpenUpdateTab: () -> Unit,
    availableRelease: MobileReleaseInfo?,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val overlayRunning by AppStateBus.overlayRunning.collectAsState()
    val liveScreen by AppStateBus.liveScreenActive.collectAsState()
    val liveAudio by AppStateBus.liveAudioActive.collectAsState()
    val engineCfg by AppStateBus.engineConfig.collectAsState()
    val curOrig by AppStateBus.currentOriginal.collectAsState()
    val curTrans by AppStateBus.currentTranslated.collectAsState()
    val statusText by AppStateBus.statusText.collectAsState()

    var hasOverlayPerm by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    var hasMicPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }

    // Re-check permissions every time user returns from Android Settings
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                hasOverlayPerm = Settings.canDrawOverlays(ctx)
                hasMicPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    var quickInput by remember { mutableStateOf("") }
    var quickResult by remember { mutableStateOf("") }
    var quickBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Optional subtle update banner
        if (availableRelease != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(QingYiBlueSoft)
                    .border(1.dp, QingYiBlueBorder, RoundedCornerShape(13.dp))
                    .clickable(onClick = onOpenUpdateTab)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "发现新版本 v${availableRelease.version}",
                        color = QingYiBlueDark,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text("轻触直接应用内下载安装，无需跳转网页", color = QingYiBlue, fontSize = 11.5.sp)
                }
                Text("去更新", color = QingYiBlue, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 1. Hero Launchpad Card
        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("悬浮字幕控制舱", color = QingYiInkPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    // Permission pills
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (hasOverlayPerm) QingYiGreenSoft else QingYiAmberSoft)
                            .clickable(enabled = !hasOverlayPerm, onClick = onRequestOverlayPermission)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (hasOverlayPerm) "悬浮窗已授权" else "授权悬浮窗",
                            color = if (hasOverlayPerm) QingYiGreen else QingYiAmber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (hasMicPerm) QingYiGreenSoft else QingYiSurfaceSubtle)
                            .clickable(enabled = !hasMicPerm, onClick = onRequestAudioPermission)
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = if (hasMicPerm) "录音已授权" else "授权录音",
                            color = if (hasMicPerm) QingYiGreen else QingYiInkMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Button(
                onClick = onToggleOverlay,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (overlayRunning) QingYiRedSoft else QingYiBlue,
                    contentColor = if (overlayRunning) QingYiRed else Color.White,
                ),
                border = if (overlayRunning) BorderStroke(1.dp, QingYiRedBorder) else null,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(vertical = 13.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (overlayRunning) "关闭全局悬浮字幕" else "开启全局悬浮字幕",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Source & Target Language Pickers
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("识别语言", color = QingYiInkMuted, fontSize = 12.sp, modifier = Modifier.width(54.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("auto" to "自动", "ja" to "日语", "en" to "英语", "ko" to "韩语").forEach { (code, label) ->
                            PillChip(
                                label = label,
                                selected = engineCfg.sourceLang == code,
                                onClick = {
                                    AppStateBus.updateEngineConfig(ctx) { it.copy(sourceLang = code) }
                                    MobileTranslator.clearCache()
                                }
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("目标语言", color = QingYiInkMuted, fontSize = 12.sp, modifier = Modifier.width(54.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("zh-CN" to "简体中文", "zh-TW" to "繁體中文", "en" to "English", "ja" to "日本語").forEach { (code, label) ->
                            PillChip(
                                label = label,
                                selected = engineCfg.targetLang == code,
                                onClick = {
                                    AppStateBus.updateEngineConfig(ctx) { it.copy(targetLang = code) }
                                    MobileTranslator.clearCache()
                                }
                            )
                        }
                    }
                }
            }
        }

        // 2. 2x2 Quick Action Grid (Screen + Snip + Region + Audio)
        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("屏幕与声音实时翻译", color = QingYiInkPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "设为底部字幕区",
                    color = QingYiBlue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(QingYiBlueSoft)
                        .clickable {
                            AppStateBus.updateCaptureRegion(ctx, RectF(0.06f, 0.72f, 0.94f, 0.92f))
                            Toast.makeText(ctx, "已重置为标准底部字幕监控带", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                ActionTile(
                    title = "框选区域",
                    caption = "拖动锁定监控带",
                    active = false,
                    onClick = onPickRegion,
                    modifier = Modifier.weight(1f)
                )
                ActionTile(
                    title = if (liveScreen) "停止盯屏" else "开始盯屏",
                    caption = if (liveScreen) "正在监控字幕变化" else "自动识别画面字幕",
                    active = liveScreen,
                    primaryAccent = !liveScreen,
                    onClick = onToggleLiveScreen,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                ActionTile(
                    title = "框选截屏翻译",
                    caption = "静图/漫画单次译",
                    active = false,
                    onClick = onStartSnip,
                    modifier = Modifier.weight(1f)
                )
                ActionTile(
                    title = if (liveAudio) "停止听译" else "开始听译",
                    caption = if (engineCfg.audioSource == "internal") "手机系统内录" else "麦克风语音识别",
                    active = liveAudio,
                    primaryAccent = !liveAudio,
                    onClick = onToggleAudio,
                    modifier = Modifier.weight(1f)
                )
            }

            SegmentedBar(
                options = listOf("mic" to "麦克风说话", "internal" to "手机系统内录（联动电脑）"),
                selectedKey = engineCfg.audioSource,
                onSelect = { src -> AppStateBus.updateEngineConfig(ctx) { it.copy(audioSource = src) } }
            )

            if (statusText.isNotBlank() && statusText != "就绪") {
                Text(
                    text = "当前状态：$statusText",
                    color = QingYiInkMuted,
                    fontSize = 12.sp
                )
            }
        }

        // 3. Live Subtitle Mirror Strip
        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("最近一条译文", color = QingYiInkPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "复制译文",
                    color = QingYiBlue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { copyTextWithToast(ctx, curTrans, "已复制当前译文") }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(QingYiSurfaceSubtle)
                    .border(1.dp, QingYiBorder, RoundedCornerShape(11.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(curTrans, color = QingYiInkPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                if (curOrig.isNotBlank() && curOrig != curTrans) {
                    Text(curOrig, color = QingYiInkMuted, fontSize = 12.sp)
                }
            }
        }

        // 4. Compact Quick Text Translate Card
        StudioCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("快速文本翻译", color = QingYiInkPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Bold)
                if (quickInput.isNotEmpty()) {
                    Text(
                        text = "清空",
                        color = QingYiInkMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable {
                            quickInput = ""
                            quickResult = ""
                        }
                    )
                }
            }
            OutlinedTextField(
                value = quickInput,
                onValueChange = { quickInput = it },
                placeholder = { Text("输入或粘贴外语（如：フリーレン、本当に綺麗だね！）", fontSize = 13.sp, color = QingYiInkMuted) },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(11.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = QingYiBlue,
                    unfocusedBorderColor = QingYiBorder,
                    focusedContainerColor = QingYiSurface,
                    unfocusedContainerColor = QingYiSurfaceSubtle,
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = !quickBusy && quickInput.isNotBlank(),
                onClick = {
                    val src = quickInput.trim()
                    if (src.isEmpty()) return@Button
                    scope.launch {
                        quickBusy = true
                        quickResult = "翻译中..."
                        val trans = runCatching { MobileTranslator.translate(src, forceRefresh = true) }
                            .getOrElse { "翻译失败：${it.message ?: "请检查网络"}" }
                        quickResult = trans
                        AppStateBus.publishSubtitle("text", src, trans)
                        quickBusy = false
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = QingYiBlue),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (quickBusy) "翻译中..." else "立即翻译并同步到悬浮字幕", fontWeight = FontWeight.SemiBold)
            }
            if (quickResult.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(QingYiBlueSoft)
                        .border(1.dp, QingYiBlueBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(quickResult, color = QingYiInkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "复制",
                        color = QingYiBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { copyTextWithToast(ctx, quickResult) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LyricsStyleTab(onResetOverlayPosition: () -> Unit) {
    val ctx = LocalContext.current
    val st by AppStateBus.style.collectAsState()
    val glossary by AppStateBus.glossary.collectAsState()

    val mainSwatches = listOf(
        "#FFFFFF" to android.graphics.Color.parseColor("#FFFFFF"),
        "#BAE6FD" to android.graphics.Color.parseColor("#BAE6FD"),
        "#FDE68A" to android.graphics.Color.parseColor("#FDE68A"),
        "#A7F3D0" to android.graphics.Color.parseColor("#A7F3D0"),
        "#FBCFE8" to android.graphics.Color.parseColor("#FBCFE8"),
        "#E2E8F0" to android.graphics.Color.parseColor("#E2E8F0"),
    )
    val strokeSwatches = listOf(
        "#1E293B" to android.graphics.Color.parseColor("#1E293B"),
        "#0F2942" to android.graphics.Color.parseColor("#0F2942"),
        "#1F242D" to android.graphics.Color.parseColor("#1F242D"),
        "#132A24" to android.graphics.Color.parseColor("#132A24"),
        "#3B0764" to android.graphics.Color.parseColor("#3B0764"),
        "#000000" to android.graphics.Color.parseColor("#000000"),
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // True WYSIWYG Native Canvas Preview over dark-to-bright anime backdrop
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1E293B), Color(0xFF475569), Color(0xFFCBD5E1))
                    )
                )
                .padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { c ->
                    LyricsCanvasView(c).apply {
                        translatedText = "芙莉莲，这个魔法真的很漂亮！"
                        originalText = "フリーレン、この魔法は本当に綺麗だね！"
                        previousTranslatedText = "上一句：那我们继续向北出发吧"
                        danmakuLines = listOf(
                            "上一句：那我们继续向北出发吧",
                            "芙莉莲，这个魔法真的很漂亮！"
                        )
                    }
                },
                update = { view ->
                    view.glossaryTerms = glossary.values.toList()
                    view.styleConfig = st
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        StudioCard {
            Text("显示模式与双语顺序", color = QingYiInkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            SegmentedBar(
                options = listOf("subtitle" to "标准字幕（影院双句）", "danmaku" to "轻量弹幕流"),
                selectedKey = st.displayMode,
                onSelect = { m -> AppStateBus.updateStyle(ctx) { it.copy(displayMode = m) } }
            )
            SegmentedBar(
                options = listOf("trans_top" to "译文在上 · 原文在下", "orig_top" to "原文在上 · 译文在下"),
                selectedKey = st.bilingualOrder,
                onSelect = { ord -> AppStateBus.updateStyle(ctx) { it.copy(bilingualOrder = ord) } }
            )
        }

        StudioCard {
            Text("预设主题与配色", color = QingYiInkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MOBILE_LYRICS_PRESETS.forEach { preset ->
                    PillChip(
                        label = preset.title,
                        selected = st.presetKey == preset.key,
                        onClick = { AppStateBus.applyPreset(ctx, preset) }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("主字色", color = QingYiInkMuted, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                mainSwatches.forEach { (_, intCol) ->
                    val sel = st.colorBottom == intCol
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(intCol))
                            .border(
                                width = if (sel) 2.5.dp else 1.dp,
                                color = if (sel) QingYiBlue else QingYiBorder,
                                shape = CircleShape
                            )
                            .clickable {
                                AppStateBus.updateStyle(ctx) { it.copy(colorBottom = intCol, presetKey = "custom") }
                            }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("描边色", color = QingYiInkMuted, fontSize = 12.sp, modifier = Modifier.width(44.dp))
                strokeSwatches.forEach { (_, intCol) ->
                    val sel = st.strokeColor == intCol
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(intCol))
                            .border(
                                width = if (sel) 2.5.dp else 1.dp,
                                color = if (sel) QingYiBlue else QingYiBorder,
                                shape = CircleShape
                            )
                            .clickable {
                                AppStateBus.updateStyle(ctx) { it.copy(strokeColor = intCol, presetKey = "custom") }
                            }
                    )
                }
            }

            HorizontalDivider(color = QingYiBorder)

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("文字大小", color = QingYiInkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text("${st.baseFontSp.toInt()} sp", color = QingYiBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = st.baseFontSp,
                    onValueChange = { v -> AppStateBus.updateStyle(ctx) { it.copy(baseFontSp = v) } },
                    valueRange = 14f..36f,
                    colors = SliderDefaults.colors(thumbColor = QingYiBlue, activeTrackColor = QingYiBlue)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("描边粗细", color = QingYiInkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text("${"%.1f".format(st.strokeWidthDp)} dp", color = QingYiBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Slider(
                    value = st.strokeWidthDp,
                    onValueChange = { v -> AppStateBus.updateStyle(ctx) { it.copy(strokeWidthDp = v) } },
                    valueRange = 0f..6f,
                    colors = SliderDefaults.colors(thumbColor = QingYiBlue, activeTrackColor = QingYiBlue)
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("底板透明", color = QingYiInkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                    Text(
                        if (st.bgAlpha == 0) "全透明" else "${(st.bgAlpha * 100 / 255)}%",
                        color = QingYiBlue,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Slider(
                    value = st.bgAlpha.toFloat(),
                    onValueChange = { v -> AppStateBus.updateStyle(ctx) { it.copy(bgAlpha = v.toInt()) } },
                    valueRange = 0f..220f,
                    colors = SliderDefaults.colors(thumbColor = QingYiBlue, activeTrackColor = QingYiBlue)
                )
            }
        }

        StudioCard {
            Text("观影增强开关", color = QingYiInkPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            SwitchSettingRow("显示双语对照", "长原文自动双行折行，不截断", st.bilingual) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(bilingual = c) }
            }
            SwitchSettingRow("词表角色名高亮", "译文中命中词表的专有名词柔和提亮", st.highlightGlossary) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(highlightGlossary = c) }
            }
            SwitchSettingRow("长句自动缩放字号", checked = st.autoScaleFont) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(autoScaleFont = c) }
            }
            SwitchSettingRow("保留上一句防语速过快", checked = st.keepPrevLine) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(keepPrevLine = c) }
            }
            SwitchSettingRow("6 秒无新台词自动淡出隐藏", checked = st.autoHideSeconds > 0) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(autoHideSeconds = if (c) 6 else 0) }
            }
            SwitchSettingRow("底板贴合文字宽度", checked = st.fitBgToText) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(fitBgToText = c) }
            }
            SwitchSettingRow("底部锚定防跳动", checked = st.anchorBottom) { c ->
                AppStateBus.updateStyle(ctx) { it.copy(anchorBottom = c) }
            }

            OutlinedButton(
                onClick = onResetOverlayPosition,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, QingYiBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("复位悬浮字幕到底部居中", color = QingYiInkPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun EditAndGlossaryTab() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val curOrig by AppStateBus.currentOriginal.collectAsState()
    val curTrans by AppStateBus.currentTranslated.collectAsState()
    val glossary by AppStateBus.glossary.collectAsState()
    val history by AppStateBus.history.collectAsState()
    val cfg by AppStateBus.engineConfig.collectAsState()

    var subMode by remember { mutableStateOf("history") } // "history" | "glossary"
    var editTrans by remember(curTrans) { mutableStateOf(curTrans) }
    var searchQuery by remember { mutableStateOf("") }
    var newSrc by remember { mutableStateOf("") }
    var newDst by remember { mutableStateOf("") }
    var glossSyncTip by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SegmentedBar(
            options = listOf(
                "history" to "翻译记录 (${history.size})",
                "glossary" to "专有词表 (${glossary.size})"
            ),
            selectedKey = subMode,
            onSelect = { subMode = it }
        )

        if (subMode == "history") {
            StudioCard {
                Text("快速精修当前字幕", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                OutlinedTextField(
                    value = editTrans,
                    onValueChange = { editTrans = it },
                    label = { Text("当前悬浮译文") },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { copyTextWithToast(ctx, editTrans, "已复制当前译文") },
                        shape = RoundedCornerShape(9.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("复制译文", color = QingYiInkBody)
                    }
                    Button(
                        onClick = {
                            AppStateBus.editCurrentSubtitle(curOrig, editTrans)
                            Toast.makeText(ctx, "已更新悬浮字幕", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = QingYiBlue),
                        shape = RoundedCornerShape(9.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("应用到悬浮窗", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            StudioCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("历史字幕时间线", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "导出 SRT",
                            color = QingYiBlue,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(QingYiBlueSoft)
                                .clickable {
                                    if (history.isEmpty()) {
                                        Toast.makeText(ctx, "暂无翻译记录可导出", Toast.LENGTH_SHORT).show()
                                        return@clickable
                                    }
                                    runCatching {
                                        val srtFile = AppStateBus.exportHistorySrt(ctx)
                                        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", srtFile)
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_STREAM, uri)
                                            putExtra(Intent.EXTRA_SUBJECT, "轻译字幕导出.srt")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                        ctx.startActivity(Intent.createChooser(share, "分享或保存 SRT 字幕文件"))
                                    }.onFailure {
                                        Toast.makeText(ctx, "导出失败：${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                        if (history.isNotEmpty()) {
                            Text(
                                text = "清空",
                                color = QingYiRed,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(QingYiRedSoft)
                                    .clickable {
                                        AppStateBus.clearHistory()
                                        Toast.makeText(ctx, "已清空历史记录", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜索原文或译文关键词", fontSize = 13.sp, color = QingYiInkMuted) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                val filtered = remember(history, searchQuery) {
                    val q = searchQuery.trim()
                    val rev = history.asReversed()
                    if (q.isEmpty()) rev else rev.filter {
                        it.translated.contains(q, ignoreCase = true) || it.original.contains(q, ignoreCase = true)
                    }
                }

                if (filtered.isEmpty()) {
                    Text(
                        text = if (history.isEmpty()) {
                            "开启屏幕盯屏、截屏或语音翻译后，译文会自动保存在这里，支持一键复制、重新上屏与导出 SRT。"
                        } else {
                            "未找到匹配“$searchQuery”的历史记录。"
                        },
                        color = QingYiInkMuted,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    filtered.take(60).forEach { rec ->
                        val srcBadge = when (rec.source) {
                            "screen" -> "盯屏"
                            "snip" -> "截屏"
                            "audio_mic", "audio_internal" -> "语音"
                            "text" -> "文本"
                            else -> "字幕"
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(11.dp))
                                .background(QingYiSurfaceSubtle)
                                .border(1.dp, QingYiBorder, RoundedCornerShape(11.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = srcBadge,
                                    color = QingYiBlue,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(QingYiBlueSoft)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(
                                        text = "上屏",
                                        color = QingYiInkBody,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.clickable {
                                            AppStateBus.editCurrentSubtitle(rec.original, rec.translated)
                                            Toast.makeText(ctx, "已推送到悬浮字幕", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                    Text(
                                        text = "复制",
                                        color = QingYiBlue,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.clickable { copyTextWithToast(ctx, rec.translated) }
                                    )
                                }
                            }
                            Text(rec.translated, color = QingYiInkPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            if (rec.original.isNotBlank() && rec.original != rec.translated) {
                                Text(rec.original, color = QingYiInkMuted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        } else {
            StudioCard {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("专有名词词表", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    if (cfg.pcLanUrl.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val n = runCatching { MobileTranslator.syncGlossaryFromPcLan(ctx, cfg.pcLanUrl) }.getOrDefault(-1)
                                    glossSyncTip = if (n >= 0) "已与电脑端双向同步，共 $n 条词条" else "同步失败，请检查电脑端局域网连接"
                                }
                            },
                            shape = RoundedCornerShape(9.dp)
                        ) {
                            Text("同步电脑词表", fontSize = 12.sp)
                        }
                    }
                }
                if (glossSyncTip.isNotBlank()) {
                    Text(glossSyncTip, color = QingYiBlue, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newSrc,
                        onValueChange = { newSrc = it },
                        label = { Text("外语原词") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = newDst,
                        onValueChange = { newDst = it },
                        label = { Text("固定译名") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f)
                    )
                }
                Button(
                    enabled = newSrc.isNotBlank() && newDst.isNotBlank(),
                    onClick = {
                        AppStateBus.putGlossaryTerm(ctx, newSrc, newDst)
                        MobileTranslator.clearCache()
                        newSrc = ""
                        newDst = ""
                        Toast.makeText(ctx, "已存入词表并生效", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = QingYiBlue),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("添加词条", fontWeight = FontWeight.SemiBold)
                }

                glossary.entries.forEach { (k, v) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(QingYiSurfaceSubtle)
                            .border(1.dp, QingYiBorder, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(k, color = QingYiInkPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text("→", color = QingYiInkMuted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 8.dp))
                        Text(v, color = QingYiBlueDark, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(
                            text = "删除",
                            color = QingYiRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    AppStateBus.removeGlossaryTerm(ctx, k)
                                    MobileTranslator.clearCache()
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EngineSettingsTab(
    initialAvailableRelease: MobileReleaseInfo?,
    onReleaseUpdated: (MobileReleaseInfo?) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by AppStateBus.engineConfig.collectAsState()

    var apiBase by remember(cfg.llmApiBase) { mutableStateOf(cfg.llmApiBase) }
    var apiKey by remember(cfg.llmApiKey) { mutableStateOf(cfg.llmApiKey) }
    var modelName by remember(cfg.llmModel) { mutableStateOf(cfg.llmModel) }
    var pcLan by remember(cfg.pcLanUrl) { mutableStateOf(cfg.pcLanUrl) }
    var whisperBase by remember(cfg.whisperCloudBase) { mutableStateOf(cfg.whisperCloudBase) }
    var whisperKey by remember(cfg.whisperCloudKey) { mutableStateOf(cfg.whisperCloudKey) }
    var syncMsg by remember { mutableStateOf("") }
    var showAdvancedAudio by remember { mutableStateOf(false) }

    val installedVer = remember { MobileUpdater.getInstalledVersion(ctx) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var downloadingApk by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var updateStatus by remember {
        mutableStateOf(
            if (initialAvailableRelease != null) "发现新版本 v${initialAvailableRelease.version}，可直接点击下方按钮一键更新" else ""
        )
    }
    var availableRelease by remember(initialAvailableRelease) { mutableStateOf(initialAvailableRelease) }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        StudioCard {
            Text("翻译引擎与识屏频率", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    "auto_free" to "自动竞速（推荐）",
                    "cn_direct" to "国内直连免代理",
                    "deepseek" to "DeepSeek 大模型",
                    "pc_lan" to "联动电脑端"
                ).forEach { (code, label) ->
                    PillChip(
                        label = label,
                        selected = cfg.transEngine == code,
                        onClick = {
                            AppStateBus.updateEngineConfig(ctx) { it.copy(transEngine = code) }
                            MobileTranslator.clearCache()
                        }
                    )
                }
            }

            Text("盯屏扫描间隔", color = QingYiInkMuted, fontSize = 12.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    350L to "0.35 秒极速",
                    550L to "0.55 秒标准",
                    850L to "0.85 秒省电",
                    1200L to "1.2 秒低耗",
                ).forEach { (ms, label) ->
                    PillChip(
                        label = label,
                        selected = cfg.pollIntervalMs == ms,
                        onClick = { AppStateBus.updateEngineConfig(ctx) { it.copy(pollIntervalMs = ms) } }
                    )
                }
            }

            if (cfg.transEngine == "deepseek" || apiKey.isNotBlank()) {
                HorizontalDivider(color = QingYiBorder)
                OutlinedTextField(
                    value = apiBase,
                    onValueChange = { apiBase = it },
                    label = { Text("大模型接口地址") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = modelName,
                    onValueChange = { modelName = it },
                    label = { Text("模型名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        StudioCard {
            Text("电脑端局域网联动", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text("填入电脑端「偏好设置」显示的局域网地址，即可共享电脑词表与免费本地语音听译。", color = QingYiInkMuted, fontSize = 12.sp)
            OutlinedTextField(
                value = pcLan,
                onValueChange = { pcLan = it },
                label = { Text("局域网地址（如 http://192.168.1.8:18765）") },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = if (showAdvancedAudio) "收起云端语音接口配置" else "展开云端 Whisper 语音接口（可选）",
                color = QingYiBlue,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { showAdvancedAudio = !showAdvancedAudio }
            )
            if (showAdvancedAudio) {
                OutlinedTextField(
                    value = whisperBase,
                    onValueChange = { whisperBase = it },
                    label = { Text("云端 Whisper 接口地址") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = whisperKey,
                    onValueChange = { whisperKey = it },
                    label = { Text("云端 Whisper API Key") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (syncMsg.isNotBlank()) {
                Text(syncMsg, color = QingYiBlue, fontSize = 12.5.sp)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            syncMsg = "正在测试连接电脑端..."
                            val ms = MobileTranslator.pingPcLan(pcLan)
                            syncMsg = if (ms > 0) "电脑端已连通（延迟 ${ms} ms）" else "无法连接电脑端，请确认同一 Wi-Fi 且电脑端已打开"
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("测试连接", fontSize = 12.5.sp)
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val n = runCatching { MobileTranslator.syncGlossaryFromPcLan(ctx, pcLan) }.getOrDefault(-1)
                            syncMsg = if (n >= 0) "词表双向同步成功，共 $n 条" else "同步失败，请先确认电脑端已连通"
                        }
                    },
                    shape = RoundedCornerShape(9.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("同步词表", fontSize = 12.5.sp)
                }
            }

            Button(
                onClick = {
                    AppStateBus.updateEngineConfig(ctx) {
                        it.copy(
                            llmApiBase = apiBase.trim(),
                            llmApiKey = apiKey.trim(),
                            llmModel = modelName.trim(),
                            pcLanUrl = pcLan.trim(),
                            whisperCloudBase = whisperBase.trim(),
                            whisperCloudKey = whisperKey.trim(),
                            transEngine = if (apiKey.isNotBlank() && it.transEngine == "auto_free") "deepseek" else it.transEngine
                        )
                    }
                    MobileTranslator.clearCache()
                    syncMsg = "设置已保存"
                },
                colors = ButtonDefaults.buttonColors(containerColor = QingYiBlue),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("保存设置", fontWeight = FontWeight.SemiBold)
            }
        }

        StudioCard {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("软件版本与在线更新", color = QingYiInkPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("当前版本：轻译 v$installedVer", color = QingYiInkMuted, fontSize = 12.5.sp)
                }
                OutlinedButton(
                    enabled = !checkingUpdate && !downloadingApk,
                    onClick = {
                        scope.launch {
                            checkingUpdate = true
                            updateStatus = "正在检查最新版本..."
                            runCatching { MobileUpdater.fetchLatestRelease() }
                                .onSuccess { info ->
                                    if (MobileUpdater.isNewer(info.version, installedVer)) {
                                        availableRelease = info
                                        onReleaseUpdated(info)
                                        updateStatus = "发现新版本 v${info.version}，可直接在应用内下载安装"
                                    } else {
                                        availableRelease = null
                                        onReleaseUpdated(null)
                                        updateStatus = "当前已是最新版本（v$installedVer）"
                                    }
                                }
                                .onFailure { err ->
                                    updateStatus = "检查失败：${err.message ?: "请检查网络连接"}"
                                }
                            checkingUpdate = false
                        }
                    },
                    shape = RoundedCornerShape(9.dp)
                ) {
                    Text(if (checkingUpdate) "检查中..." else "检查更新", fontSize = 12.5.sp)
                }
            }

            if (updateStatus.isNotBlank()) {
                Text(updateStatus, color = QingYiBlue, fontSize = 12.5.sp)
            }

            val rel = availableRelease
            if (rel != null) {
                Text(
                    text = rel.releaseNotes,
                    color = QingYiInkBody,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(QingYiSurfaceSubtle)
                        .border(1.dp, QingYiBorder, RoundedCornerShape(10.dp))
                        .padding(11.dp)
                )
                if (downloadingApk) {
                    LinearProgressIndicator(
                        progress = { downloadProgress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                        color = QingYiBlue,
                        trackColor = Color(0xFFE2E8F0)
                    )
                }
                val sizeMb = if (rel.apkSize > 0) " · ${"%.1f".format(rel.apkSize / (1024.0 * 1024.0))} MB" else ""
                Button(
                    enabled = !downloadingApk && rel.apkUrl.isNotBlank(),
                    onClick = {
                        val readyFile = downloadedApkFile
                        if (readyFile != null && readyFile.exists()) {
                            MobileUpdater.triggerApkInstall(ctx, readyFile)
                            return@Button
                        }
                        scope.launch {
                            downloadingApk = true
                            downloadProgress = 0f
                            updateStatus = "正在下载新版安装包 v${rel.version}..."
                            runCatching {
                                MobileUpdater.downloadApk(ctx, rel.apkUrl) { dl, total ->
                                    scope.launch(Dispatchers.Main) {
                                        if (total > 0) {
                                            downloadProgress = dl.toFloat() / total.toFloat()
                                            val pct = (downloadProgress * 100).toInt().coerceIn(0, 100)
                                            updateStatus = "正在下载 v${rel.version}... $pct% (${"%.1f".format(dl / (1024.0 * 1024.0))} MB)"
                                        }
                                    }
                                }
                            }.onSuccess { apkFile ->
                                downloadedApkFile = apkFile
                                downloadingApk = false
                                updateStatus = "下载完成，正在调起系统安装程序..."
                                withContext(Dispatchers.Main) {
                                    MobileUpdater.triggerApkInstall(ctx, apkFile)
                                }
                            }.onFailure { err ->
                                downloadingApk = false
                                updateStatus = "下载失败：${err.message ?: "网络异常，请重试"}"
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = QingYiBlue),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = when {
                            downloadingApk -> "正在下载更新..."
                            downloadedApkFile?.exists() == true -> "立即安装 v${rel.version}"
                            else -> "应用内一键更新 v${rel.version}$sizeMb"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
