package io.github.sergio120602.launcherito

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.sergio120602.launcherito.player.PlaybackService
import io.github.sergio120602.launcherito.ui.Dialogs
import io.github.sergio120602.launcherito.ui.LauncheritoTheme
import io.github.sergio120602.launcherito.ui.LauncheritoViewModel
import io.github.sergio120602.launcherito.ui.NewSongPanel
import io.github.sergio120602.launcherito.ui.PlayerScreen
import io.github.sergio120602.launcherito.ui.PlaylistDialogs
import io.github.sergio120602.launcherito.ui.StartScreen
import io.github.sergio120602.launcherito.ui.BottomBar
import io.github.sergio120602.launcherito.ui.VideoSurface

class MainActivity : ComponentActivity() {
    private val vm: LauncheritoViewModel by viewModels()
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Al girar la pantalla la actividad se crea de nuevo con el mismo intent: no se vuelve a abrir.
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            LauncheritoTheme(largeText = vm.largeText) {
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                    if (uris.isNotEmpty()) vm.addFiles(uris)
                }
                LauncheritoScreen(vm) { picker.launch(arrayOf("audio/mpeg")) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** «Abrir con → Launcherito» con un .mp3, o compartir una lista desde la app de Spotify o de YouTube Music. */
    private fun handleIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data?.let { vm.addFiles(listOf(it), persist = false) }
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.openSharedText(it) }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.appShown()
        // Conectarse al servicio lo arranca; Media3 lo deja en primer plano mientras suena música.
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controller?.let(MediaController::releaseFuture)
        controller = null
        if (!isChangingConfigurations) vm.appHidden()   // al girar la pantalla sigue sonando
        vm.saveAll()
        super.onStop()
    }
}

@Composable
private fun LauncheritoScreen(vm: LauncheritoViewModel, onLoadFiles: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Hueco invisible para el vídeo de la canción que se está probando (si no se ve en el panel de una
        // canción nueva): se oye pero no se ve, porque la pantalla (con fondo negro) se dibuja encima.
        if (!(vm.newSong != null && vm.newSongOriginal)) vm.previewVideo?.let { preview ->
            key(preview) { VideoSurface(preview, visible = false, modifier = Modifier.size(400.dp, 225.dp)) }
        }
        Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
            if (vm.playerVisible) PlayerScreen(vm, onLoadFiles)
            else Column {
                Box(Modifier.weight(1f)) { StartScreen(vm, onLoadFiles) }
                // En el menú principal el vídeo sigue a la vista, en pequeño.
                if (vm.audioFromVideo) BottomBar(vm, onGoToSong = vm::showPlayer)
            }
        }
        vm.newSong?.let { NewSongPanel(vm, it) }
        Dialogs(vm)
        PlaylistDialogs(vm)
    }
}
