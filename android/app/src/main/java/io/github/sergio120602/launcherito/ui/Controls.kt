package io.github.sergio120602.launcherito.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * La barra, los tiempos y los botones. Hay un solo juego de controles en cada vista: dentro de la
 * portada que suena (TileControls) o abajo, cuando no se ve o en artistas y géneros.
 */
@Composable
fun PlayerControls(vm: LauncheritoViewModel, modifier: Modifier = Modifier) {
    val shown = if (vm.isSeeking) vm.seekValue else vm.position
    val large = LocalLargeText.current
    val skip = if (large) 36.dp else 30.dp
    Column(modifier) {
        Slider(
            value = shown.coerceIn(0f, maxOf(1f, vm.duration)),
            onValueChange = vm::seekDrag,
            onValueChangeFinished = vm::seekEnd,
            valueRange = 0f..maxOf(1f, vm.duration),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Accent,
                inactiveTrackColor = TrackColor,
            ),
            modifier = Modifier.fillMaxWidth().height(32.dp),
        )
        // Tiempos y, en medio, la posición en la lista (en la fila de los botones ya no cabe).
        Row(Modifier.fillMaxWidth()) {
            Text(formatTime(shown), color = Muted, fontSize = 12.sp)
            Text(vm.positionText, color = Muted, fontSize = 12.sp, maxLines = 1,
                textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            Text(formatTime(vm.duration), color = Muted, fontSize = 12.sp)
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Corazón: la que suena en Favoritos (rosa si ya lo está).
            val key = vm.currentKey
            val favorite = vm.isFavorite(key)
            IconButton(onClick = { key?.let(vm::toggleFavorite) }, enabled = key != null) {
                Icon(
                    if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (favorite) "Quitar de Favoritos" else "Añadir a Favoritos",
                    tint = if (favorite) FavoritePink else Color.White.copy(alpha = if (key != null) 1f else 0.4f),
                )
            }
            IconButton(onClick = vm::toggleShuffle) {
                Icon(
                    Icons.Rounded.Shuffle,
                    contentDescription = if (vm.shuffle) "Aleatorio: activado" else "Aleatorio: desactivado (orden alfabético)",
                    tint = if (vm.shuffle) Accent else Muted,
                )
            }
            IconButton(onClick = vm::previous) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = "Anterior", modifier = Modifier.size(skip))
            }
            FilledIconButton(
                onClick = vm::togglePlay,
                modifier = Modifier.size(if (large) 66.dp else 56.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Accent, contentColor = Color.White),
            ) {
                Icon(
                    if (vm.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (vm.isPlaying) "Pausar" else "Reproducir",
                    modifier = Modifier.size(if (large) 38.dp else 32.dp),
                )
            }
            IconButton(onClick = vm::next) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "Siguiente", modifier = Modifier.size(skip))
            }
            // ＋: la que suena a una playlist (o a una nueva).
            IconButton(onClick = { vm.songMenuKey = key }, enabled = key != null) {
                Icon(
                    Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Añadir a una playlist",
                    tint = Muted.copy(alpha = if (key != null) 1f else 0.4f),
                )
            }
        }
    }
}

/** La barra con los tiempos a los lados, en una sola línea. */
@Composable
fun SeekRow(vm: LauncheritoViewModel, modifier: Modifier = Modifier) {
    val shown = if (vm.isSeeking) vm.seekValue else vm.position
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime(shown), color = Muted, fontSize = 12.sp, maxLines = 1)
        Slider(
            value = shown.coerceIn(0f, maxOf(1f, vm.duration)),
            onValueChange = vm::seekDrag,
            onValueChangeFinished = vm::seekEnd,
            valueRange = 0f..maxOf(1f, vm.duration),
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Accent, inactiveTrackColor = TrackColor),
            modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 8.dp),
        )
        Text(formatTime(vm.duration), color = Muted, fontSize = 12.sp, maxLines = 1)
    }
}

/** Anterior, reproducir y siguiente; con [extras], también Favoritos, aleatorio y añadir a una playlist. */
@Composable
fun PlayButtons(vm: LauncheritoViewModel, modifier: Modifier = Modifier, extras: Boolean = false) {
    val key = vm.currentKey
    Row(modifier, horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        if (extras) {
            val favorite = vm.isFavorite(key)
            SmallButton(
                if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (favorite) "Quitar de Favoritos" else "Añadir a Favoritos", if (favorite) FavoritePink else Color.White,
            ) { key?.let(vm::toggleFavorite) }
            SmallButton(
                Icons.Rounded.Shuffle, if (vm.shuffle) "Aleatorio: activado" else "Aleatorio: desactivado (orden alfabético)",
                if (vm.shuffle) Accent else Muted, onClick = vm::toggleShuffle,
            )
        }
        SmallButton(Icons.Rounded.SkipPrevious, "Anterior", size = 28.dp, onClick = vm::previous)
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(Accent).clickable(role = Role.Button, onClick = vm::togglePlay),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (vm.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (vm.isPlaying) "Pausar" else "Reproducir", modifier = Modifier.size(30.dp),
            )
        }
        SmallButton(Icons.Rounded.SkipNext, "Siguiente", size = 28.dp, onClick = vm::next)
        if (extras) SmallButton(Icons.AutoMirrored.Rounded.PlaylistAdd, "Añadir a una playlist", Muted) { vm.songMenuKey = key }
    }
}

/** Botón de 40 × 48: con los de Material (48 × 48) no caben al lado del mini vídeo. */
@Composable
private fun SmallButton(icon: ImageVector, description: String, tint: Color = Color.White, size: Dp = 24.dp, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp, 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(size)) }
}

/**
 * Los controles de la portada que suena, en su parte de abajo: título, barra y botones, sin pasar de lo
 * que deja libre el vídeo: si queda poco sitio ([artistBelow] false), el artista va al lado del título.
 */
@Composable
fun TileControls(vm: LauncheritoViewModel, modifier: Modifier = Modifier, artistBelow: Boolean = true, badge: @Composable (() -> Unit)? = null) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (badge != null) {
                badge()
                Spacer(Modifier.width(8.dp))
            }
            Text(
                buildAnnotatedString {
                    append(vm.title)
                    if (!artistBelow && vm.artist.isNotEmpty()) withStyle(SpanStyle(color = Muted, fontWeight = FontWeight.Normal, fontSize = 13.sp)) {
                        append("  ·  ${vm.artist}")
                    }
                },
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(vm.positionText, color = Muted, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
        if (artistBelow) Text(vm.artist, color = Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SeekRow(vm)
        PlayButtons(vm, Modifier.fillMaxWidth(), extras = true)
    }
}

fun formatTime(seconds: Float): String {
    val total = seconds.toInt().coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
