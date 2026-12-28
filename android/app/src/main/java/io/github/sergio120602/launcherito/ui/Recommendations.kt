package io.github.sergio120602.launcherito.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.sergio120602.launcherito.data.OnlineTrack
import io.github.sergio120602.launcherito.data.SongCover
import io.github.sergio120602.launcherito.data.SongTags
import io.github.sergio120602.launcherito.data.YouTubeMusicLibrary

/**
 * Seis canciones recomendadas según la que suena, encima de los controles: Tuyas (de «Tus canciones»)
 * o Nuevas (de YouTube Music). Ocupa lo justo, y con el móvil tumbado no sale: no quedaría sitio para
 * las canciones.
 */
@Composable
fun RecommendationStrip(vm: LauncheritoViewModel, modifier: Modifier = Modifier) {
    if (vm.currentKey == null || LocalConfiguration.current.screenHeightDp < 480) return
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Recomendadas", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                modifier = Modifier.padding(start = 6.dp, end = 8.dp),
            )
            TabChip("Tuyas", !vm.recommendNew) { vm.showRecommendTab(false) }
            TabChip("Nuevas", vm.recommendNew) { vm.showRecommendTab(true) }
        }
        val new = vm.newPicks
        // Otra canción u otra pestaña: se empieza otra vez por la primera.
        key(vm.recommendNew, vm.currentKey) {
            Row(Modifier.height(56.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (vm.recommendNew) {
                    new.orEmpty().forEach { track ->
                        RecommendCard(track.title, track.artists, YouTubeMusicLibrary.thumbnailUrl(track)) { vm.openNewSong(track) }
                    }
                } else {
                    vm.ownPicks.forEach { song ->
                        RecommendCard(song.title.ifEmpty { SongTags.fallbackTitle(song.key) }, song.artist, SongCover(song.key)) {
                            vm.pickOwnRecommendation(song.key)
                        }
                    }
                }
                if (if (vm.recommendNew) new.isNullOrEmpty() else vm.ownPicks.isEmpty()) {
                    Text(
                        when {
                            !vm.recommendNew -> "Guarda más canciones y aquí saldrán las que mejor van con la que suena."
                            vm.newPicksError.isNotEmpty() -> vm.newPicksError
                            new == null -> "Buscando canciones nuevas…"
                            else -> "No hay canciones nuevas parecidas a esta."
                        },
                        color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RecommendCard(title: String, artist: String, cover: Any?, onClick: () -> Unit) {
    Row(
        Modifier.width(176.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Escuchar", onClick = onClick).padding(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallCover(cover, 42.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(artist, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Una canción nueva a pantalla completa: la portada del álbum (o su vídeo, en vista original), la barra
 * de reproducción y Guardar. Suena sin guardarla; al cerrar vuelve la música que había. Va en la misma
 * ventana que lo demás (no en un cuadro) porque el vídeo se mueve hasta aquí sin volver a cargarse.
 */
@Composable
fun NewSongPanel(vm: LauncheritoViewModel, track: OnlineTrack) {
    BackHandler(onBack = vm::closeNewSong)
    BoxWithConstraints(
        // Lo de debajo no se puede tocar mientras está abierto.
        Modifier.fillMaxSize().background(Color(0xFF121212)).pointerInput(Unit) { detectTapGestures { } }
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        val coverSize = (maxHeight - 290.dp).coerceIn(200.dp, 480.dp)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Canción nueva", color = Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::closeNewSong) { Icon(Icons.Rounded.Close, contentDescription = "Cerrar") }
            }
            Spacer(Modifier.size(6.dp))
            NewSongPicture(vm, track, Modifier.widthIn(max = if (vm.newSongOriginal && vm.previewVideoReady) 560.dp else coverSize))
            Spacer(Modifier.size(16.dp))
            Text(track.title, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            Text(track.artists, fontSize = 15.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (vm.newSongError.isNotEmpty()) Text(vm.newSongError, fontSize = 13.sp, color = DangerRed, textAlign = TextAlign.Center)
            Spacer(Modifier.size(8.dp))
            PreviewSeekBar(vm, Modifier.widthIn(max = 480.dp).fillMaxWidth())
            Spacer(Modifier.size(4.dp))
            Row(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                // Dice la vista a la que se cambia, como el botón del reproductor.
                Box(Modifier.weight(1f)) {
                    Text(
                        if (vm.newSongOriginal) "Ver portada" else "Vista original", fontSize = 13.sp, maxLines = 1, softWrap = false,
                        modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Pill).clickable(onClick = vm::toggleNewSongView)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
                FilledIconButton(
                    onClick = vm::toggleNewSong, modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Accent, contentColor = Color.White),
                ) {
                    Icon(
                        if (vm.previewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (vm.previewPlaying) "Pausar" else "Escuchar", modifier = Modifier.size(36.dp),
                    )
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { SaveButton(vm, track) }
            }
        }
    }
}

/** La portada (marco cuadrado) o el vídeo (16:9). Hasta que el vídeo tiene imagen lo tapa la portada. */
@Composable
private fun NewSongPicture(vm: LauncheritoViewModel, track: OnlineTrack, modifier: Modifier) {
    val showVideo = vm.newSongOriginal && vm.previewVideoReady
    Box(
        modifier.fillMaxWidth().aspectRatio(if (showVideo) 16f / 9f else 1f).clip(RoundedCornerShape(16.dp)).background(EmptyFill),
        contentAlignment = Alignment.Center,
    ) {
        val video = vm.previewVideo
        if (video != null && vm.newSongOriginal) {
            key(video) { VideoSurface(video, visible = showVideo, modifier = Modifier.fillMaxSize()) }
        }
        if (!showVideo) {
            Box(Modifier.fillMaxSize().background(EmptyFill), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = PlaceholderColor, modifier = Modifier.size(96.dp))
                AsyncImage(
                    track.coverUrl ?: YouTubeMusicLibrary.thumbnailUrl(track), contentDescription = "Portada de ${track.title}",
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
