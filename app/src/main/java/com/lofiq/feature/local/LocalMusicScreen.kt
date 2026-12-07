package com.lofiq.feature.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.lofiq.core.common.TimeFormatUtils
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.CollectionDetailScreen
import com.lofiq.ui.components.glass.*
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocalMusicScreen(
    playbackEngine: PlaybackEngine,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val isLiquidGlass = isLiquidGlassActive()

    val audioPermission = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
    }

    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED
        )
    }

    var permissionRequestedOnce by remember { mutableStateOf(false) }
    var permissionDeniedByUser by remember { mutableStateOf(false) }
    var localSongs by remember { mutableStateOf<List<Song>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasPermission = isGranted
        if (isGranted) {
            permissionDeniedByUser = false
            isLoading = true
            coroutineScope.launch {
                localSongs = scanDeviceAudio(context)
                isLoading = false
            }
        } else {
            permissionDeniedByUser = true
            isLoading = false
        }
    }

    // Auto-prompt system dialog on entry if not already granted; if already granted, directly scan
    LaunchedEffect(hasPermission) {
        if (hasPermission) {
            isLoading = true
            localSongs = scanDeviceAudio(context)
            isLoading = false
        } else if (!permissionRequestedOnce) {
            permissionRequestedOnce = true
            permissionLauncher.launch(audioPermission)
        }
    }

    val currentSong by playbackEngine.currentSongFlow.collectAsState()
    val isPlaying by playbackEngine.isPlayingFlow.collectAsState()
    val currentPlayingId = currentSong?.id

    val rescanAction: () -> Unit = {
        if (hasPermission) {
            isLoading = true
            coroutineScope.launch {
                localSongs = scanDeviceAudio(context)
                isLoading = false
            }
        } else {
            permissionLauncher.launch(audioPermission)
        }
    }

    if (hasPermission && !isLoading) {
        CollectionDetailScreen(
            title = "Local Music",
            subtitle = "Device Storage",
            typeLabel = "ON DEVICE",
            tracks = localSongs,
            isPlaying = isPlaying,
            currentSongId = currentPlayingId,
            onBack = onNavigateBack,
            onPlaySong = { song, queue ->
                val index = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                playbackEngine.playQueue(queue, index, sourceType = com.lofiq.core.model.QueueSourceType.LOCAL_MUSIC)
            },
            onPlayAll = {
                if (localSongs.isNotEmpty()) {
                    playbackEngine.playQueue(localSongs, 0, sourceType = com.lofiq.core.model.QueueSourceType.LOCAL_MUSIC)
                }
            },
            onShuffle = {
                if (localSongs.isNotEmpty()) {
                    val shuffled = localSongs.shuffled()
                    playbackEngine.playQueue(shuffled, 0, sourceType = com.lofiq.core.model.QueueSourceType.LOCAL_MUSIC)
                }
            },
            heroPlaceholderIcon = Icons.Rounded.AudioFile,
            emptyStateMessage = "No audio files found on device",
            topBarExtraAction = {
                IconButton(
                    onClick = rescanAction,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .then(
                            if (isLiquidGlass) {
                                Modifier
                                    .background(LiquidGlassTokens.PillGlassFill)
                                    .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                            } else {
                                Modifier.background(Color.Black.copy(alpha = 0.40f))
                            }
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Rescan Device Audio",
                        tint = AccentWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
            },
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(BackgroundBlack)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = onNavigateBack,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .then(
                                if (isLiquidGlass) {
                                    Modifier
                                        .background(LiquidGlassTokens.PillGlassFill)
                                        .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                } else {
                                    Modifier.background(Color.Black.copy(alpha = 0.40f))
                                }
                            )
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = AccentWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Text(
                        text = "Local Music",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = AccentWhite
                        )
                    )

                    Spacer(modifier = Modifier.size(42.dp))
                }

                if (!hasPermission && permissionDeniedByUser) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(SurfaceElevated)
                                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)), RoundedCornerShape(24.dp))
                                .padding(24.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF2563EB).copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderShared,
                                    contentDescription = null,
                                    tint = Color(0xFF60A5FA),
                                    modifier = Modifier.size(36.dp)
                                )
                            }

                            Text(
                                text = "Storage Permission Needed",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = AccentWhite,
                                    fontSize = 20.sp
                                ),
                                textAlign = TextAlign.Center
                            )

                            Text(
                                text = "To browse and play music files stored on your device without internet, LofiQ needs access to your local audio storage.",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = TextSecondary,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp
                                ),
                                textAlign = TextAlign.Center
                            )

                            Spacer(modifier = Modifier.height(4.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onNavigateBack,
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = TextSecondary),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Go Back", fontWeight = FontWeight.SemiBold)
                                }

                                Button(
                                    onClick = { permissionLauncher.launch(audioPermission) },
                                    shape = RoundedCornerShape(20.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFF2563EB),
                                        contentColor = Color.White
                                    ),
                                    modifier = Modifier.weight(1.3f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Allow Access", color = Color.White, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CircularProgressIndicator(
                                color = Color(0xFF2563EB),
                                modifier = Modifier.size(38.dp),
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = if (isLoading) "Scanning local music files..." else "Accessing audio storage...",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = TextSecondary,
                                    fontSize = 13.sp
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

private suspend fun scanDeviceAudio(context: Context): List<Song> = withContext(Dispatchers.IO) {
    val songList = mutableListOf<Song>()
    val projection = arrayOf(
        MediaStore.Audio.Media._ID,
        MediaStore.Audio.Media.TITLE,
        MediaStore.Audio.Media.ARTIST,
        MediaStore.Audio.Media.ALBUM,
        MediaStore.Audio.Media.DURATION,
        MediaStore.Audio.Media.ALBUM_ID,
        MediaStore.Audio.Media.DATA
    )

    // Filter out clips shorter than 20 seconds, and non-music audio flags where available
    val selection = StringBuilder().apply {
        append("${MediaStore.Audio.Media.IS_MUSIC} != 0")
        append(" AND ${MediaStore.Audio.Media.DURATION} >= 20000")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            append(" AND (${MediaStore.Audio.Media.IS_RINGTONE} == 0 OR ${MediaStore.Audio.Media.IS_RINGTONE} IS NULL)")
            append(" AND (${MediaStore.Audio.Media.IS_NOTIFICATION} == 0 OR ${MediaStore.Audio.Media.IS_NOTIFICATION} IS NULL)")
            append(" AND (${MediaStore.Audio.Media.IS_ALARM} == 0 OR ${MediaStore.Audio.Media.IS_ALARM} IS NULL)")
        }
    }.toString()

    val excludedFolderKeywords = listOf(
        "/call",
        "callrecording",
        "call_rec",
        "/recording",
        "/recordings",
        "/voice recorder",
        "/sound recorder",
        "/sound_recorder",
        "/voicemail",
        "/whatsapp",
        "/telegram",
        "/ringtones",
        "/notifications",
        "/alarms",
        "/.trashed",
        "/.cache",
        "/android/data"
    )

    try {
        val cursor = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            null,
            "${MediaStore.Audio.Media.TITLE} ASC"
        )

        cursor?.use {
            val idCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val albumIdCol = it.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val dataCol = it.getColumnIndex(MediaStore.Audio.Media.DATA)

            while (it.moveToNext()) {
                val id = it.getLong(idCol)
                val rawTitle = it.getString(titleCol) ?: ""
                val rawArtist = it.getString(artistCol) ?: ""
                val rawAlbum = it.getString(albumCol) ?: ""
                val durationMs = it.getLong(durationCol)
                val filePath = if (dataCol != -1) it.getString(dataCol) else null

                val pathLower = filePath?.lowercase() ?: ""
                val titleLower = rawTitle.lowercase()

                // Exclude call recordings, voice notes, and non-music folders
                if (excludedFolderKeywords.any { kw -> pathLower.contains(kw) }) {
                    continue
                }

                // Exclude typical dialer/recorder naming formats
                val isCallRecordingName = titleLower.startsWith("call@") ||
                        titleLower.startsWith("call ") ||
                        titleLower.startsWith("call_") ||
                        titleLower.contains("call recording") ||
                        titleLower.contains("call_record") ||
                        titleLower.startsWith("recording_") ||
                        titleLower.startsWith("rec_") ||
                        titleLower.startsWith("ptt-") ||
                        titleLower.startsWith("aud-20") ||
                        titleLower.startsWith("voice ")

                if (isCallRecordingName) {
                    continue
                }

                val title = when {
                    rawTitle.isNotBlank() && !rawTitle.equals("<unknown>", ignoreCase = true) -> rawTitle
                    !filePath.isNullOrBlank() -> File(filePath).nameWithoutExtension
                    else -> "Unknown Track"
                }

                val artist = when {
                    rawArtist.isNotBlank() && !rawArtist.equals("<unknown>", ignoreCase = true) && !rawArtist.equals("Unknown Artist", ignoreCase = true) -> rawArtist
                    else -> "Local Audio"
                }

                val album = when {
                    rawAlbum.isNotBlank() && !rawAlbum.equals("<unknown>", ignoreCase = true) -> rawAlbum
                    else -> "Device Storage"
                }

                val contentUri: Uri = ContentUris.withAppendedId(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    id
                )

                songList.add(
                    Song(
                        id = contentUri.toString(),
                        title = title,
                        artist = artist,
                        album = album,
                        durationSeconds = durationMs / 1000,
                        artworkUrl = contentUri.toString(),
                        highResArtworkUrl = contentUri.toString(),
                        sourceUrl = contentUri.toString(),
                        providerId = "local",
                        quality = AudioQuality.HIGH
                    )
                )
            }
        }
    } catch (e: Exception) {
        // Ignored
    }
    songList
}
