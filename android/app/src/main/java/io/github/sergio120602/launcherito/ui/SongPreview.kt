package io.github.sergio120602.launcherito.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import io.github.sergio120602.launcherito.data.OnlineTrack

// El vídeo de la canción que se está probando (buscador, «Del momento» y panel de una nueva). Siempre
// a la vista: en su fila o, si al desplazarse se pierde, en un mini reproductor debajo de la lista.

/** Alto máximo del vídeo en una fila: en una tableta o con el móvil tumbado, a lo ancho no cabría. */
val PreviewVideoMaxHeight = 240.dp

/**
 * El vídeo de la canción que se prueba o, hasta que tiene imagen, su portada ([cover]). Solo se pone en
 * un sitio a la vez: con [here] false aquí se queda la portada y el vídeo está en el otro.
 */
@Composable
fun PreviewVideo(vm: LauncheritoViewModel, cover: Any?, here: Boolean, modifier: Modifier) {
    val video = vm.previewVideo
    val ready = vm.previewVideoReady
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        if (here && video != null) {
            key(video) { VideoSurface(video, visible = ready, modifier = Modifier.fillMaxSize()) }
        }
        if (!here || !ready) {
            // El WebView no se puede hacer transparente: la portada se dibuja encima y lo tapa.
            Box(Modifier.fillMaxSize().background(EmptyFill), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = PlaceholderColor, modifier = Modifier.size(44.dp))
                if (cover != null) AsyncImage(cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (here && vm.previewPlaying) {
                Text(
                    "Cargando el vídeo…", fontSize = 12.sp, maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                        .clip(RoundedCornerShape(12.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/**
 * true si la fila [activeIndex] de la lista (la que se prueba, con el vídeo arriba; -1 si ninguna) ha
 * perdido de vista medio vídeo. Al empezar a probar una, la lista se mueve lo justo para que se vea entera.
 */
@Composable
fun previewLost(state: LazyListState, activeIndex: Int): Boolean {
    if (activeIndex < 0) return false
    val maxHalf = with(LocalDensity.current) { PreviewVideoMaxHeight.toPx() / 2 }
    // Mientras la fila se abre y se coloca no cuenta: el mini reproductor saldría un instante.
    var revealing by remember(state, activeIndex) { mutableStateOf(true) }
    LaunchedEffect(state, activeIndex) {
        try {
            repeat(2) { withFrameNanos { } }   // la fila aún no tiene el alto del vídeo
            val layout = state.layoutInfo
            layout.visibleItemsInfo.firstOrNull { it.index == activeIndex }?.let { row ->
                val below = row.offset + row.size - layout.viewportEndOffset
                val above = row.offset - layout.viewportStartOffset
                // Si no cabe entera, manda la parte de arriba, que es donde está el vídeo.
                val move = if (above < 0) above else below.coerceIn(0, above)
                if (move != 0) state.animateScrollBy(move.toFloat())
            }
        } finally {
            revealing = false   // también si se ha desplazado con el dedo mientras tanto
        }
    }
    val lost by remember(state, activeIndex, maxHalf) {
        derivedStateOf {
            val layout = state.layoutInfo
            val row = layout.visibleItemsInfo.firstOrNull { it.index == activeIndex }
            val middle = if (row == null) null else row.offset + minOf(layout.viewportSize.width * 9 / 32f, maxHalf)
            middle == null || middle < layout.viewportStartOffset || middle > layout.viewportEndOffset
        }
    }
    return lost && !revealing
}

/**
 * Mini reproductor de la canción que se prueba, debajo de la lista. El título lleva a su fila
 * ([onGoToSong]): el desplazamiento lo lanza la lista, porque esta barra desaparece antes de llegar.
 */
@Composable
fun PreviewBar(vm: LauncheritoViewModel, track: OnlineTrack, cover: Any?, onGoToSong: () -> Unit) {
    Surface(color = Color(0xFF1E1E1E), shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PreviewVideo(vm, cover, here = true, Modifier.size(MiniVideoWidth, MiniVideoWidth * 9 / 16).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Column(Modifier.fillMaxWidth().clickable(onClickLabel = "Ir a la canción", onClick = onGoToSong)) {
                        Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artists, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PreviewButton(vm, track)
                        ClosePreviewButton(vm)
                    }
                }
            }
            PreviewSeekBar(vm, Modifier.padding(top = 4.dp))
        }
    }
}

/** ▶ para probar la canción o, si ya suena, pausa. */
@Composable
fun PreviewButton(vm: LauncheritoViewModel, track: OnlineTrack) {
    val active = vm.previewKey == track.key
    val playing = active && vm.previewPlaying
    IconButton(onClick = { vm.togglePreview(track) }) {
        Icon(
            if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (playing) "Pausar ${track.title}" else "Escuchar ${track.title} sin guardarla",
            tint = if (active) Accent else Color.White, modifier = Modifier.size(32.dp),
        )
    }
}

/** Deja de probar la canción: su fila se cierra y vuelve la música que sonaba. */
@Composable
fun ClosePreviewButton(vm: LauncheritoViewModel) {
    IconButton(onClick = vm::closePreview, modifier = Modifier.size(40.dp)) {
        Icon(Icons.Rounded.Close, contentDescription = "Dejar de escuchar", tint = Muted, modifier = Modifier.size(20.dp))
    }
}
