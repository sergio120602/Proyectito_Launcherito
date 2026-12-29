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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                // Si no cabe todo (móvil estrecho o letra grande), se recorta este texto y no los botones.
                Text(
                    "Recomendadas", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp, end = 8.dp),
                )
                TabChip("Tuyas", !vm.recommendNew) { vm.showRecommendTab(false) }
                TabChip("Nuevas", vm.recommendNew) { vm.showRecommendTab(true) }
            }
            AutoPlaySwitch(vm)
        }
        val new = vm.newPicks
        // Otra canción u otra pestaña: se empieza otra vez por la primera.
        key(vm.recommendNew, vm.currentKey) {
            Row(Modifier.heightIn(min = 56.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                if (vm.recommendNew) {
                    new.orEmpty().forEach { NewSongCard(vm, it) }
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

/** AutoPlay: al terminar una canción se pone sola la primera recomendada. Está aquí y en el panel de una nueva. */
@Composable
private fun AutoPlaySwitch(vm: LauncheritoViewModel) {
    val on = vm.autoPlay
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).toggleable(on, role = Role.Switch, onValueChange = vm::chooseAutoPlay)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("AutoPlay", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (on) Color.White else Muted, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.size(32.dp, 18.dp).clip(CircleShape).background(if (on) Accent else Color(0xFF3A3A3A)).padding(3.dp),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.size(12.dp).background(Color.White, CircleShape)) }
    }
}

/** Otras canciones nuevas dentro del panel, parecidas a la que se está probando: se abren en él mismo. */
@Composable
private fun MoreNewSongs(vm: LauncheritoViewModel, track: OnlineTrack) {
    val picks = vm.morePicks
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Más canciones nuevas", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 6.dp, end = 8.dp),
            )
            AutoPlaySwitch(vm)
        }
        key(track.key) {
            Row(Modifier.heightIn(min = 56.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                picks.orEmpty().forEach { NewSongCard(vm, it) }
                if (picks.isNullOrEmpty()) {
                    Text(
                        when {
                            vm.morePicksError.isNotEmpty() -> vm.morePicksError
                            picks == null -> "Buscando más canciones…"
                            else -> "No hay más canciones nuevas parecidas a esta."
                        },
                        color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NewSongCard(vm: LauncheritoViewModel, track: OnlineTrack) =
    RecommendCard(track.title, track.artists, YouTubeMusicLibrary.thumbnailUrl(track)) { vm.openNewSong(track) }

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
 * Una canción nueva a pantalla completa: su vídeo, la portada del álbum al lado del título, la
 * barra de reproducción y Guardar. Suena sin guardarla; al cerrar vuelve la música que había. Va en la misma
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
        // Con el móvil tumbado, el vídeo no ocupa todo el alto: los controles quedarían fuera.
        val videoWidth = ((maxHeight - 200.dp) * 16 / 9).coerceIn(260.dp, 640.dp)
        val cover = track.coverUrl ?: YouTubeMusicLibrary.thumbnailUrl(track)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Canción nueva", color = Muted, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                IconButton(onClick = vm::closeNewSong) { Icon(Icons.Rounded.Close, contentDescription = "Cerrar") }
            }
            Spacer(Modifier.size(6.dp))
            PreviewVideo(
                vm, cover, here = true,
                Modifier.widthIn(max = videoWidth).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(16.dp)),
            )
            Spacer(Modifier.size(14.dp))
            // La portada del álbum, que el vídeo ya no enseña, al lado del título.
            Row(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SmallCover(cover, 84.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(track.title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(track.artists, fontSize = 15.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (vm.newSongError.isNotEmpty()) Text(vm.newSongError, fontSize = 13.sp, color = DangerRed, textAlign = TextAlign.Center)
            Spacer(Modifier.size(8.dp))
            PreviewSeekBar(vm, Modifier.widthIn(max = 480.dp).fillMaxWidth())
            Spacer(Modifier.size(4.dp))
            Row(
                Modifier.widthIn(max = 480.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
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
            Spacer(Modifier.size(12.dp))
            MoreNewSongs(vm, track)
        }
    }
}
