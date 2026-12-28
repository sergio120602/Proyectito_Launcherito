package io.github.sergio120602.launcherito.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import io.github.sergio120602.launcherito.data.AppUpdate
import io.github.sergio120602.launcherito.data.AppUpdater
import io.github.sergio120602.launcherito.data.CatalogUnavailableException
import io.github.sergio120602.launcherito.data.UpdateException
import io.github.sergio120602.launcherito.data.GenreInfo
import io.github.sergio120602.launcherito.data.ListImportException
import io.github.sergio120602.launcherito.data.MosaicArrangement
import io.github.sergio120602.launcherito.data.MusicCatalog
import io.github.sergio120602.launcherito.data.OnlineSongs
import io.github.sergio120602.launcherito.data.OnlineSource
import io.github.sergio120602.launcherito.data.Playlist
import io.github.sergio120602.launcherito.data.SavedSong
import io.github.sergio120602.launcherito.data.SongLibrary
import io.github.sergio120602.launcherito.data.SongTags
import io.github.sergio120602.launcherito.data.OnlineTrack
import io.github.sergio120602.launcherito.data.TrendingList
import io.github.sergio120602.launcherito.data.TrendingPlaylists
import io.github.sergio120602.launcherito.data.TrendingWorker
import io.github.sergio120602.launcherito.data.UserPlaylist
import io.github.sergio120602.launcherito.data.UserPlaylists
import io.github.sergio120602.launcherito.data.YouTubeCollection
import io.github.sergio120602.launcherito.data.YouTubeFound
import io.github.sergio120602.launcherito.data.YouTubeMusicLibrary
import io.github.sergio120602.launcherito.data.YouTubeSearchKind
import io.github.sergio120602.launcherito.data.SimilarText
import io.github.sergio120602.launcherito.data.YouTubeLinks
import io.github.sergio120602.launcherito.player.PlayerHolder
import io.github.sergio120602.launcherito.player.YouTubeVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

enum class Section { Songs, Artists, Genres, Playlists, Trending }

/** Dónde va el vídeo de la canción: a la vista en la vista original, u oculto (solo se oye). */
enum class VideoHost { Single, Hidden }

const val UNCLASSIFIED = "Sin clasificar"

data class SongMeta(
    val title: String,
    val artist: String,
    val genre: GenreInfo? = null,
    val classified: Boolean = false,
) {
    val genreName: String get() = genre?.name ?: UNCLASSIFIED
}

/** Una portada del mosaico. [baseSpan]: celdas de lado elegidas por el usuario o automáticas. */
class Tile(val key: String) {
    var baseSpan by mutableIntStateOf(1)
    val source: OnlineSource? = OnlineSongs.sourceOf(key)   // null: un .mp3
}

/** Tarjeta de un artista o de un género. [pictureArtist]: artista cuya foto se usa si no hay otra. */
data class Category(val name: String, val count: Int, val picture: String?, val pictureArtist: String?)

data class SearchResult(val key: String, val title: String, val artist: String, val highlight: IntRange?)

data class DeleteRow(val key: String, val title: String, val artist: String, val source: OnlineSource?, val missing: Boolean)

/**
 * Toda la lógica de la pantalla (lo que en Windows hace MainWindow.xaml.cs). Los campos con
 * mutableStateOf son observados por Compose: al cambiarlos, la pantalla se redibuja sola.
 */
class LauncheritoViewModel(app: Application) : AndroidViewModel(app) {
    private val context get() = getApplication<Application>()
    private val player = PlayerHolder.get(app)
    private val playlist = Playlist(SongTags::fallbackTitle)   // el aleatorio empieza activado
    private val library = SongLibrary(app)
    private val catalog = MusicCatalog(app)
    private val arrangement = MosaicArrangement(app)
    private val userLists = UserPlaylists(app)
    private val collator = Collator.getInstance().apply { strength = Collator.SECONDARY }
    private val settings = app.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    /**
     * Letra grande o pequeña. Se recuerda; la primera vez se elige según la letra que tenga el móvil
     * (grande si la tiene aumentada).
     */
    var largeText by mutableStateOf(
        settings.getBoolean(LARGE_TEXT_KEY, app.resources.configuration.fontScale > 1.15f)
    )
        private set

    fun chooseLargeText(large: Boolean) {
        largeText = large
        settings.edit().putBoolean(LARGE_TEXT_KEY, large).apply()
    }

    /** Al terminar una canción se pone sola la primera recomendada. Se recuerda; al principio, activado. */
    var autoPlay by mutableStateOf(settings.getBoolean(AUTO_PLAY_KEY, true))
        private set

    fun chooseAutoPlay(on: Boolean) {
        autoPlay = on
        settings.edit().putBoolean(AUTO_PLAY_KEY, on).apply()
    }

    /** La app está a la vista (si no, AutoPlay no abre el panel de las nuevas: fuera de la app no sonaría). */
    var appVisible = false

    // ─────────────────────────────── Estado de la pantalla ───────────────────────────────

    /** false: menú principal. true: reproductor. */
    var playerVisible by mutableStateOf(false)
        private set
    var section by mutableStateOf(Section.Songs)
        private set
    var mosaicView by mutableStateOf(false)
        private set
    var isEditing by mutableStateOf(false)
        private set

    /** Las portadas en el orden del mosaico. */
    val tiles = mutableStateListOf<Tile>()
    private val tileByKey = HashMap<String, Tile>()

    /** El mosaico del reproductor: la que suena lleva los controles; mantener pulsada una abre su menú. */
    val mainMosaic = MosaicModel(
        tiles = tiles,
        isEditing = { isEditing },
        activeKey = { currentKey },
        onSelect = ::selectSong,
        onLongPress = { songMenuKey = it },
        onMove = ::moveTileBefore,
        onRemember = ::rememberArrangement,
        bottomBar = true,
    )

    var currentKey by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var title by mutableStateOf("")
        private set
    var artist by mutableStateOf("")
        private set
    var shuffle by mutableStateOf(playlist.shuffle)
        private set
    var positionText by mutableStateOf("")
        private set
    var position by mutableFloatStateOf(0f)     // segundos
        private set
    var duration by mutableFloatStateOf(0f)
        private set
    var isSeeking by mutableStateOf(false)
        private set
    var seekValue by mutableFloatStateOf(0f)
        private set

    var statusText by mutableStateOf("")        // avisos de las listas y del vídeo
        private set
    var statusSource by mutableStateOf<OnlineSource?>(null)   // de qué servicio es el aviso (para su color)
        private set
    private var statusClear: Job? = null
    var catalogStatus by mutableStateOf("")     // progreso de la clasificación con Deezer
        private set

    var libraryCount by mutableIntStateOf(library.count)
        private set
    var unloadedCount by mutableIntStateOf(0)
        private set

    /** Mensaje que se muestra en un cuadro de diálogo (null: ninguno). */
    var message by mutableStateOf<String?>(null)
    var messageTitle by mutableStateOf("Launcherito")
        private set

    // Artistas y géneros
    val meta = mutableStateMapOf<String, SongMeta>()
    val artistPictures = mutableStateMapOf<String, String?>()
    private val picturesRequested = HashSet<String>()
    var openCategory by mutableStateOf<String?>(null)
        private set
    private val pending = ArrayDeque<String>()   // canciones por clasificar con Deezer
    private var classifying = false

    private val localSongs = HashMap<String, String>()   // clave artista|título → .mp3 cargado

    // Lista de Spotify o YouTube Music: el cuadro está abierto si listDialogSource no es null (el
    // servicio con cuyo botón se ha abierto; el enlace puede ser de cualquiera de los dos).
    var listDialogSource by mutableStateOf<OnlineSource?>(null)
        private set
    var listLink by mutableStateOf("")
    var listDialogStatus by mutableStateOf("")
        private set
    var listBusy by mutableStateOf(false)
        private set

    // Borrar canciones
    var deleteRows by mutableStateOf<List<DeleteRow>?>(null)
        private set
    val deleteChecked = mutableStateMapOf<String, Boolean>()
    var confirmDelete by mutableStateOf(false)

    // Buscador
    var searchQuery by mutableStateOf("")

    // Vídeo de YouTube de la canción que suena, manejado con los controles de la app: a la vista en la
    // vista original y, para las de Spotify y YouTube Music, oculto en las demás. Mientras audioFromVideo es true el
    // sonido sale del vídeo y el .mp3 está cerrado.
    var songVideo by mutableStateOf<YouTubeVideo?>(null)
        private set
    var videoHost by mutableStateOf<VideoHost?>(null)
        private set
    var videoShown by mutableStateOf(false)      // en la vista original se ve el vídeo (no la carátula)
        private set
    var videoStatus by mutableStateOf<String?>(null)
        private set
    private var videoFailedFor: String? = null   // .mp3 sin vídeo: suena el archivo y no se reintenta
    private var skippedInARow = 0                // canciones de Spotify o YouTube Music sin vídeo saltadas seguidas
    private var songVideoPlaying = false
    private var songVideoStarted = false         // ya se ha cargado la página (luego solo se cambian los vídeos)
    private var songVideoVersion = 0             // invalida búsquedas de vídeo de una canción que ya no suena
    private var audioFromVideo = false
    private var videoTime = 0.0
    private var videoDuration = 0.0

    private var metadataVersion = 0              // invalida lecturas de etiquetas de una canción que ya no suena

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (audioFromVideo) return
            when (state) {
                Player.STATE_READY -> {
                    skippedInARow = 0
                    duration = max(1f, player.duration / 1000f)
                }
                Player.STATE_ENDED -> songEnded()
            }
        }

        // La notificación, los auriculares o una llamada también pausan y reanudan.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!audioFromVideo && player.mediaItemCount > 0) isPlaying = playWhenReady
        }

        override fun onPlayerError(error: PlaybackException) = mediaFailed(error)
    }

    init {
        player.addListener(playerListener)
        PlayerHolder.onNext = ::next
        PlayerHolder.onPrevious = ::previous
        updateLibraryButtons()
        // Barra de progreso del .mp3 (la del vídeo la mueve el propio vídeo).
        viewModelScope.launch {
            while (true) {
                if (isPlaying && !audioFromVideo && !isSeeking) position = player.currentPosition / 1000f
                delay(250)
            }
        }
    }

    // ─────────────────────────────── Cargar canciones ───────────────────────────────

    /**
     * Añade los .mp3 elegidos en el selector o abiertos con «Abrir con». [persist]: se guarda el
     * permiso para leerlos también al volver a abrir la app (solo con el selector de archivos).
     */
    fun addFiles(uris: List<Uri>, persist: Boolean = true) {
        val valid = mutableListOf<String>()
        var rejected = 0
        for (uri in uris) {
            val name = SongTags.queryName(context, uri)
            val type = context.contentResolver.getType(uri)
            if (type != "audio/mpeg" && type != "audio/mp3") {
                rejected++
                continue
            }
            if (persist) {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                    // Sin permiso duradero: suena ahora, pero puede no estar al volver a abrir la app.
                }
            }
            val key = uri.toString()
            if (name != null) SongTags.rememberName(key, name)
            valid.add(key)
        }
        if (rejected > 0) showMessage("Solo se admiten archivos .mp3. Se han ignorado $rejected archivo(s).")
        if (valid.isEmpty()) return

        // Se guardan en «Tus canciones»; el título y el artista se apuntan al leer sus etiquetas.
        library.add(valid.map { SavedSong(it, SongTags.fallbackTitle(it)) })
        addToPlaylist(valid)
    }

    /**
     * Añade canciones (.mp3, de Spotify o de YouTube Music) a la lista y al mosaico. Devuelve cuántas son
     * nuevas. Si la lista estaba vacía empieza a sonar [startWith] (o la primera).
     */
    private fun addToPlaylist(songs: List<String>, startWith: String? = null): Int {
        // Al añadir otras canciones mientras suena una playlist, deja de ser solo esa playlist.
        if (!loadingSession && (sessionListId != null || sessionTrendingId != null)) leaveSession()
        val before = playlist.count
        val wasEmpty = before == 0
        val added = playlist.add(songs)
        syncMosaic()
        classify(songs)

        // Al pasar de una canción a varias se cambia sola a la vista mosaico.
        if (before <= 1 && playlist.count > 1 && !mosaicView) showMosaic(true)

        // Si ya estaba sonando algo, las nuevas canciones se añaden a la lista sin interrumpirla.
        val first = if (startWith != null) playlist.jumpTo(startWith) else playlist.current
        if (wasEmpty && first != null) playSong(first) else updatePosition()
        showPlayer()   // también si se han añadido desde el menú principal
        return added
    }

    // ─────────────────────── Listas de Spotify y YouTube Music ───────────────────────

    /**
     * Abre el cuadro del enlace con el título y el color de [source]. Si se pasa un enlace
     * (compartido desde la app de Spotify o de YouTube Music), ya aparece pegado y manda el suyo.
     */
    fun openListDialog(source: OnlineSource, link: String? = null) {
        val shared = link?.let { OnlineSongs.parseLink(it) }
        if (shared != null) listLink = link.trim()
        listDialogStatus = ""
        listDialogSource = shared?.source ?: source
    }

    /**
     * Lo compartido desde otra app: se abre el cuadro del enlace, el de su servicio si es el enlace
     * de una lista (ya pegado) o, si no se reconoce, el de Spotify vacío.
     */
    fun openSharedText(text: String) {
        openListDialog(OnlineSongs.parseLink(text)?.source ?: OnlineSource.Spotify, text)
    }

    fun closeListDialog() {
        if (!listBusy) listDialogSource = null   // mientras se lee la lista no se cierra
    }

    /**
     * Lee la lista de Spotify o YouTube Music y añade sus canciones al mosaico. Las que ya están en
     * un .mp3 cargado no se repiten (suena el .mp3 entero); las demás suenan con su vídeo de YouTube.
     */
    fun addList() {
        if (listBusy) return
        val link = OnlineSongs.parseLink(listLink)
        if (link == null) {
            listDialogStatus = "Ese enlace no es de una lista ni de un álbum de Spotify o YouTube Music."
            return
        }
        viewModelScope.launch {
            listBusy = true
            listDialogStatus = "Leyendo la lista en ${OnlineSongs.name(link.source)}…"
            val list = try {
                OnlineSongs.load(link)
            } catch (e: ListImportException) {
                listDialogStatus = e.message ?: ""
                return@launch
            } finally {
                listBusy = false
            }

            val keys = mutableListOf<String>()
            val saved = mutableListOf<SavedSong>()
            var owned = 0
            for (track in list.tracks) {
                if (OnlineSongs.matchKey(track.artists, track.title) in localSongs) owned++
                else {
                    keys.add(track.key)
                    saved.add(SavedSong.fromTrack(track))
                }
            }
            library.add(saved)
            val added = addToPlaylist(keys)

            val summary = mutableListOf("«${list.name}»: ${songs(added)} añadida${if (added == 1) "" else "s"}")
            if (owned > 0) summary.add("$owned ya la${if (owned == 1) "" else "s"} tenías en .mp3")
            if (keys.size > added) summary.add("${keys.size - added} ya estaba${if (keys.size - added == 1) "" else "n"}")
            val text = if (list.tracks.isEmpty()) "«${list.name}» no tiene canciones." else summary.joinToString("  ·  ")

            // Si no se ha añadido nada el cuadro sigue abierto con la explicación; si no, se cierra.
            if (added == 0) {
                listDialogStatus = text
                return@launch
            }
            listDialogSource = null
            listLink = ""
            showStatus(text, list.source)
        }
    }

    /**
     * Quita las canciones de Spotify o YouTube Music que ya están en un .mp3 cargado: suena el
     * archivo, que está entero. La que está sonando se deja hasta que se cambie de canción.
     */
    private fun removeOnlineDuplicates() {
        val current = playlist.current
        val duplicates = playlist.songList.filter { key ->
            val track = OnlineSongs.tryGet(key)
            key != current && track != null && OnlineSongs.matchKey(track.artists, track.title) in localSongs
        }
        if (playlist.remove(duplicates) == 0) return
        // En Favoritos y en las playlists pasa a estar el .mp3, en el mismo sitio.
        for (key in duplicates) {
            val track = OnlineSongs.tryGet(key) ?: continue
            localSongs[OnlineSongs.matchKey(track.artists, track.title)]?.let { userLists.replace(key, it) }
        }
        listsChanged()
        duplicates.forEach { meta.remove(it) }
        library.remove(duplicates)   // tampoco hace falta guardarla: ya está guardado el .mp3
        syncMosaic()
        updatePosition()
    }

    /** Aviso durante unos segundos; [source] decide su color (rojo YouTube Music, verde Spotify, gris el resto). */
    private fun showStatus(text: String, source: OnlineSource? = null) {
        statusText = text
        statusSource = source
        statusClear?.cancel()
        statusClear = viewModelScope.launch {
            delay(12_000)
            statusText = ""
        }
    }

    private fun showMessage(text: String, title: String = "Launcherito") {
        messageTitle = title
        message = text
    }

    // ─────────────────────── Tus canciones y Borrar canciones ───────────────────────

    private fun updateLibraryButtons() {
        libraryCount = library.count
        unloadedCount = unloadedSongs().size
    }

    /**
     * Comprueba si la app puede leer cada .mp3: tiene el permiso guardado o ya está cargado. Pide al
     * sistema la lista de permisos una sola vez, no una por canción.
     */
    private fun availability(): (String) -> Boolean {
        val permitted = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission }.mapTo(HashSet()) { it.uri.toString() }
        return { key -> OnlineSongs.isOnline(key) || key in tileByKey || key in permitted }
    }

    /** Guardadas que no están en el mosaico y se pueden cargar. */
    private fun unloadedSongs(): List<SavedSong> {
        val available = availability()
        return library.all.filter { it.key !in tileByKey && available(it.key) }
    }

    /** Carga todas las canciones guardadas que aún no están en el mosaico. */
    fun loadLibrary() {
        val songs = unloadedSongs().map { song ->
            if (song.isOnline) OnlineSongs.register(song.toTrack()) else SongTags.rememberName(song.key, song.title)
            song.key
        }
        if (songs.isNotEmpty()) addToPlaylist(songs)
        showPlayer()   // aunque ya estuvieran todas cargadas

        val available = availability()
        val missing = library.all.count { !available(it.key) }
        if (missing > 0) {
            showMessage(
                (if (missing == 1) "1 canción guardada ya no se puede abrir" else "$missing canciones guardadas ya no se pueden abrir") +
                    " (¿se ha movido o borrado el archivo?). Puedes quitarlas con «Borrar canciones»."
            )
        }
    }

    fun openDeleteDialog() {
        viewModelScope.launch {
            val songs = library.all
            // Comprobar si cada .mp3 sigue ahí obliga a abrirlo: fuera del hilo principal.
            val rows = withContext(Dispatchers.IO) {
                songs.map { song ->
                    DeleteRow(song.key, song.title, song.artist, song.source, !song.isOnline && !canOpen(song.key))
                }
            }
            deleteChecked.clear()
            deleteRows = rows
        }
    }

    private fun canOpen(key: String): Boolean = try {
        context.contentResolver.openFileDescriptor(Uri.parse(key), "r")?.close()
        true
    } catch (_: Exception) {
        false
    }

    fun closeDeleteDialog() {
        deleteRows = null
        deleteChecked.clear()
        confirmDelete = false
    }

    fun toggleSelectAll() {
        val rows = deleteRows ?: return
        val select = rows.any { deleteChecked[it.key] != true }
        rows.forEach { deleteChecked[it.key] = select }
    }

    val markedForDelete: List<String> get() = deleteChecked.filterValues { it }.keys.toList()

    val deleteQuestion: String
        get() {
            val count = markedForDelete.size
            return (if (count == library.count) "¿Borrar todas tus canciones guardadas?" else "¿Borrar ${songs(count)} de «Tus canciones»?") +
                "\nLos archivos .mp3 del móvil no se borran."
        }

    fun deleteMarked() {
        val keys = markedForDelete
        if (keys.isEmpty()) return
        library.remove(keys)
        userLists.forget(keys)   // tampoco siguen en Favoritos ni en las playlists
        listsChanged()
        // Ya no hace falta poder leerlos.
        for (key in keys.filter { !OnlineSongs.isOnline(it) }) {
            try {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(key), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }
        closeDeleteDialog()
        removeFromSession(keys)
        updateLibraryButtons()
    }

    /**
     * Quita del mosaico y de la lista las canciones borradas. Si sonaba una de ellas, pasa a la
     * siguiente que quede; si no queda ninguna, se vuelve al menú principal.
     */
    private fun removeFromSession(keys: List<String>) {
        val gone = keys.toHashSet()
        val currentGone = playlist.current?.let { it in gone } == true
        val wasPlaying = isPlaying
        if (currentGone) stop()

        gone.forEach { meta.remove(it) }
        localSongs.entries.removeAll { it.value in gone }
        playlist.remove(gone)              // todas menos la que suena…
        if (currentGone) playlist.removeCurrent()   // …que se quita aparte
        syncMosaic()
        updatePosition()

        if (playlist.count == 0) {
            disposeSongVideo()
            setSongTexts("", "")
            currentKey = null
            playerVisible = false
        } else if (currentGone) {
            playlist.current?.let { next ->
                playSong(next)
                if (!wasPlaying) pause()
            }
        }
    }

    // ─────────────────────────────── Reproducción ───────────────────────────────

    /** Pulsar una canción: suena (las de Spotify y YouTube Music, con su vídeo de YouTube). */
    fun selectSong(key: String) {
        playlist.jumpTo(key)?.let(::playSong)
    }

    private fun playSong(key: String) {
        yieldPreview()
        stop()
        currentKey = key
        showMetadata(key)
        updatePosition()
        recommendFor(key)
        position = 0f
        duration = 0f
        playerVisible = true

        // Suena el vídeo de YouTube en la vista original y siempre en las de Spotify y YouTube Music; si no, el .mp3.
        videoFailedFor = null
        val host = wantedVideoHost(key)
        if (host != null) startSongVideo(key, 0.0, host) else openMp3(key, 0.0)
        play()
    }

    private fun openMp3(key: String, startSeconds: Double) {
        val info = meta[key]
        val item = MediaItem.Builder()
            .setUri(key)
            .setMediaId(key)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(info?.title ?: SongTags.fallbackTitle(key))
                    .setArtist(info?.artist)
                    .build()
            )
            .build()
        player.setMediaItem(item, (startSeconds * 1000).toLong())
        player.prepare()
    }

    fun previous() {
        playlist.previous()?.let(::playSong)
    }

    fun next() {
        playlist.next()?.let(::playSong)
    }

    fun toggleShuffle() {
        playlist.shuffle = !playlist.shuffle
        shuffle = playlist.shuffle
        updatePosition()
    }

    private fun updatePosition() {
        positionText = if (playlist.count == 0) "" else "${playlist.position + 1} / ${playlist.count}"
    }

    fun togglePlay() = if (isPlaying) pause() else play()

    private fun play() {
        yieldPreview()   // no suenan dos cosas a la vez (también al darle desde la notificación)
        if (audioFromVideo) songVideo?.play() else player.play()
        isPlaying = true
    }

    private fun pause() {
        if (audioFromVideo) songVideo?.pause() else player.pause()
        isPlaying = false
    }

    private fun stop() {
        player.stop()
        player.clearMediaItems()
        // El vídeo se queda (se reutiliza para la siguiente canción), pero callado.
        songVideoVersion++
        audioFromVideo = false
        songVideo?.pause()
        isPlaying = false
    }

    private fun mediaFailed(error: PlaybackException) {
        // Libera el archivo; si no, el reproductor se quedaría con el error puesto.
        stop()
        showMessage("No se pudo reproducir «$title» y se ha quitado de la lista.\n${error.localizedMessage ?: ""}")

        playlist.current?.let { failed ->
            meta.remove(failed)
            localSongs.entries.removeAll { it.value == failed }
        }
        val next = playlist.removeCurrent()
        syncMosaic()
        if (next != null) playSong(next)
        else {
            currentKey = null
            playerVisible = false
        }
    }

    /** Ha terminado la canción (el .mp3 o su vídeo). */
    private fun songEnded() {
        // Una playlist sigue con su siguiente canción (al acabar vuelve a empezar). Fuera de ellas manda
        // AutoPlay: suena la primera recomendada o, si está desactivado, se para aquí.
        val inList = sessionListId != null || sessionTrendingId != null
        if (if (inList) playNextInList() else autoPlay && playRecommended()) return
        rewindSong()
    }

    /** La siguiente de lo que hay cargado. false si no hay más canciones. */
    private fun playNextInList(): Boolean {
        if (playlist.count <= 1) return false
        playSong(playlist.next() ?: return false)
        return true
    }

    /** Se queda parada en el principio. */
    private fun rewindSong() {
        pause()
        if (audioFromVideo) {
            songVideo?.seek(0.0)
            videoTime = 0.0
        } else {
            player.seekTo(0)
        }
        position = 0f
    }

    /** El dedo mueve la barra: el reproductor solo salta al soltarla. */
    fun seekDrag(seconds: Float) {
        isSeeking = true
        seekValue = seconds
    }

    fun seekEnd() {
        if (!isSeeking) return
        isSeeking = false
        if (audioFromVideo) {
            songVideo?.seek(seekValue.toDouble())
            videoTime = seekValue.toDouble()
        } else {
            player.seekTo((seekValue * 1000).toLong())
        }
        position = seekValue
    }

    /**
     * Pone al momento el título y el artista que ya se conocen y luego lee las etiquetas fuera del
     * hilo principal, para que la pantalla no se congele al cambiar de canción.
     */
    private fun showMetadata(key: String) {
        val version = ++metadataVersion
        val known = meta[key]
        if (known != null) setSongTexts(known.title, known.artist) else setSongTexts(SongTags.fallbackTitle(key), "")
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) { SongTags.read(context, key) }
            if (version != metadataVersion) return@launch   // mientras se leía ya se ha pasado a otra canción
            setSongTexts(info.title, info.artist)
        }
    }

    private fun setSongTexts(title: String, artist: String) {
        this.title = title
        this.artist = artist
    }

    // ─────────────────────── Vídeo de YouTube de la canción que suena ───────────────────────

    private enum class VideoProblem { Offline, NotEmbeddable, NoWebView }

    /**
     * Dónde va el vídeo de la canción: a la vista en la vista original; oculto si es de Spotify o
     * YouTube Music; en ningún sitio si es un .mp3 fuera de la vista original (suena el archivo).
     */
    private fun wantedVideoHost(key: String): VideoHost? = when {
        singleViewVisible -> VideoHost.Single
        OnlineSongs.isOnline(key) -> VideoHost.Hidden
        else -> null
    }

    /**
     * Pone el vídeo de YouTube de la canción en [host], empezando en el segundo [start]. El sonido
     * sale del vídeo y lo manejan los controles de la app. Mientras se busca se ve la carátula.
     */
    private fun startSongVideo(key: String, start: Double, host: VideoHost) {
        // El navegador se reutiliza de una canción a otra (y se cambia de sitio si hace falta).
        moveSongVideo(host)
        val version = ++songVideoVersion
        audioFromVideo = true
        songVideoPlaying = false
        videoTime = start
        videoDuration = 0.0
        showSongVideo(false)
        videoStatus = if (host == VideoHost.Single) "Buscando el vídeo en YouTube…" else null

        var video = songVideo
        if (video == null) {
            video = try {
                createSongVideo()
            } catch (_: Exception) {
                videoFailed(VideoProblem.NoWebView)   // el móvil no tiene WebView
                return
            }
            songVideo = video
            videoHost = host
            songVideoStarted = false
        }
        if (songVideoStarted) video.hold()   // el vídeo anterior no vuelve a sonar mientras se busca el nuevo
        viewModelScope.launch { loadSongVideo(key, start, version) }
    }

    private fun createSongVideo(): YouTubeVideo {
        val video = YouTubeVideo(context)
        video.onPlaying = {
            if (songVideo === video && audioFromVideo) {
                skippedInARow = 0
                songVideoPlaying = true
                if (videoHost == VideoHost.Single) showSongVideo(true)
            }
        }
        video.onEnded = {
            if (songVideo === video && audioFromVideo) songEnded()
        }
        video.onProgress = { time, total ->
            if (songVideo === video && audioFromVideo) {
                videoTime = time
                if (!isSeeking) position = time.toFloat()
                if (total > 0 && abs(total - videoDuration) > 0.5) {
                    videoDuration = total
                    duration = max(1f, total.toFloat())
                }
            }
        }
        video.onUnavailable = {
            if (songVideo === video && audioFromVideo) videoFailed(VideoProblem.NotEmbeddable)
        }
        return video
    }

    private suspend fun loadSongVideo(key: String, start: Double, version: Int) {
        val track = OnlineSongs.tryGet(key)
        val known = meta[key]
        val (title, artist) = when {
            track != null -> track.title to track.mainArtist
            known != null -> known.title to known.artist
            else -> withContext(Dispatchers.IO) { SongTags.read(context, key) }.let { it.title to it.artist }
        }
        val ids = YouTubeLinks.findVideos(key, artist, title)
        val video = songVideo
        if (version != songVideoVersion || video == null) return   // mientras se buscaba se ha cambiado de canción o de vista
        if (ids.isEmpty()) {
            videoFailed(VideoProblem.Offline)
            return
        }
        if (songVideoStarted) {
            video.load(ids, start)
        } else {
            songVideoStarted = true
            video.start(ids, start)
        }
    }

    /**
     * La canción no tiene vídeo que se pueda ver. Si es un .mp3, suena el archivo. Si es de Spotify o
     * YouTube Music no hay nada más que poner: sin conexión se para; si es solo esa, se pasa a la siguiente.
     */
    private fun videoFailed(problem: VideoProblem) {
        val key = playlist.current ?: return
        val source = OnlineSongs.sourceOf(key)
        if (source == null) {
            videoFailedFor = key   // no se vuelve a intentar al cambiar de vista
            switchToMp3(
                when (problem) {
                    VideoProblem.Offline -> "Sin conexión con YouTube: suena el .mp3"
                    VideoProblem.NoWebView -> "Este móvil no puede mostrar vídeos: suena el .mp3"
                    VideoProblem.NotEmbeddable -> "Esta canción no tiene vídeo que se pueda ver aquí: suena el .mp3"
                }
            )
            if (problem == VideoProblem.NoWebView) disposeSongVideo()
            return
        }

        videoStatus = null
        val title = SongTags.fallbackTitle(key)
        if (problem != VideoProblem.NotEmbeddable) {
            val name = OnlineSongs.name(source)
            showStatus(
                if (problem == VideoProblem.Offline) "Sin conexión con YouTube: las canciones de $name no pueden sonar"
                else "Este móvil no puede mostrar vídeos: las canciones de $name no pueden sonar",
                source,
            )
            pause()
            return
        }
        // Se salta, pero sin dar vueltas a la lista si ninguna tiene vídeo.
        val next = if (++skippedInARow < playlist.count) playlist.next() else null
        if (next != null) {
            showStatus("«$title» no tiene vídeo que se pueda ver aquí: pasa a la siguiente", source)
            playSong(next)
        } else {
            skippedInARow = 0
            showStatus("«$title» no tiene vídeo que se pueda ver aquí", source)
            pause()
        }
    }

    /**
     * Al cambiar de vista el sonido pasa a donde toca (el vídeo a la vista, el vídeo oculto o el
     * .mp3) y sigue por el mismo segundo.
     */
    private fun updateSongSource() {
        val key = playlist.current ?: return
        val wanted = wantedVideoHost(key)
        if (if (audioFromVideo) videoHost == wanted else wanted == null || videoFailedFor == key) {
            if (wanted == null && !audioFromVideo) disposeSongVideo()   // suena el .mp3: el navegador no hace falta
            return
        }

        // De la vista original al hueco oculto o al revés: el mismo vídeo cambia de sitio sin cortarse.
        if (audioFromVideo && wanted != null) {
            moveSongVideo(wanted)
            showSongVideo(wanted == VideoHost.Single && songVideoPlaying)
            if (wanted == VideoHost.Single && !songVideoPlaying) videoStatus = "Buscando el vídeo en YouTube…"
            return
        }

        val at = if (audioFromVideo) videoTime else player.currentPosition / 1000.0
        val playing = isPlaying
        if (audioFromVideo) {
            audioFromVideo = false
            disposeSongVideo()
        } else {
            player.stop()
            player.clearMediaItems()
        }

        if (wanted == null) {
            openMp3(key, at)
            if (playing) player.play()
        } else {
            startSongVideo(key, at, wanted)
            if (playing) songVideo?.play() else songVideo?.pause()
        }
    }

    /** El sonido de un .mp3 vuelve al archivo, por donde iba el vídeo (el vídeo se queda parado). */
    private fun switchToMp3(reason: String?) {
        val key = playlist.current
        if (!audioFromVideo || key == null) return
        if (reason != null) showStatus(reason)
        songVideoVersion++
        audioFromVideo = false
        songVideo?.pause()
        showSongVideo(false)
        videoStatus = null

        openMp3(key, videoTime)
        if (isPlaying) player.play()
    }

    /** Muestra el vídeo (marco 16:9) o la carátula (marco cuadrado) en la vista original. */
    private fun showSongVideo(visible: Boolean) {
        videoShown = visible
        if (visible) videoStatus = null
    }

    /** Pasa el navegador del vídeo (si lo hay) a otro hueco sin cerrarlo. */
    private fun moveSongVideo(host: VideoHost) {
        if (songVideo == null || videoHost == host) return
        videoHost = host
        if (host != VideoHost.Single) {
            showSongVideo(false)
            videoStatus = null
        }
    }

    /** Libera el navegador del vídeo. Quien lo llama decide antes de dónde sale el sonido. */
    private fun disposeSongVideo() {
        val video = songVideo ?: return
        songVideoVersion++
        songVideo = null
        songVideoStarted = false
        videoHost = null
        video.dispose()
        showSongVideo(false)
        videoStatus = null
    }

    // ─────────────────────────── Menú principal y buscador ───────────────────────────

    /** Vuelve al menú principal sin parar la música; desde allí se vuelve con «Volver al reproductor». */
    fun goHome() {
        closePreview()
        editMosaic(false)
        playlistEditing = false
        searchQuery = ""
        playerVisible = false
        updateLibraryButtons()
        // La vista original deja de verse: el vídeo pasa al hueco oculto o suena el .mp3.
        updateSongSource()
    }

    /** Muestra el reproductor si hay algo cargado. */
    fun showPlayer() {
        if (playlist.count == 0 || playerVisible) return
        playerVisible = true
        updateSongSource()
    }

    val hasSongs: Boolean get() = tiles.isNotEmpty()

    /**
     * Busca por el nombre de la canción (y por el artista) sin distinguir mayúsculas ni tildes, entre
     * las cargadas y las guardadas en «Tus canciones». Primero las que empiezan por lo escrito.
     */
    fun searchResults(): List<SearchResult> {
        val query = fold(searchQuery.trim())
        if (query.isEmpty()) return emptyList()
        val available = availability()
        return searchCandidates()
            .mapNotNull { (key, title, artist) ->
                val at = fold(title).indexOf(query)
                val inArtist = fold(artist).contains(query)
                if (at < 0 && !inArtist) null
                else Triple(SearchResult(key, title, artist, if (at >= 0) at until at + query.length else null), at, key)
            }
            .sortedWith(
                compareBy<Triple<SearchResult, Int, String>> { if (it.second == 0) 0 else if (it.second > 0) 1 else 2 }
                    .thenComparator { a, b -> collator.compare(a.first.title, b.first.title) }
            )
            .filter { available(it.third) }   // un .mp3 guardado que ya no se puede abrir no se puede poner
            .take(MAX_SEARCH_RESULTS)
            .map { it.first }
    }

    /** Cuando nada coincide: las que más se parecen a lo escrito, por si está mal escrito. */
    fun similarResults(): List<SearchResult> {
        val query = searchQuery.trim()
        val available = availability()
        return searchCandidates()
            .map { (key, title, artist) ->
                SearchResult(key, title, artist, null) to max(SimilarText.score(query, title), SimilarText.score(query, "$title $artist"))
            }
            .filter { it.second >= SimilarText.SIMILAR }
            .sortedWith(compareByDescending<Pair<SearchResult, Double>> { it.second }.thenComparator { a, b -> collator.compare(a.first.title, b.first.title) })
            .map { it.first }
            .filter { available(it.key) }
            .take(MAX_SIMILAR_RESULTS)
    }

    /** Las canciones del mosaico y, además, las guardadas que aún no están cargadas. */
    private fun searchCandidates(): List<Triple<String, String, String>> {
        val seen = HashSet<String>()
        val result = mutableListOf<Triple<String, String, String>>()
        for (tile in tiles) {
            seen.add(tile.key)
            val known = meta[tile.key]
            val track = OnlineSongs.tryGet(tile.key)
            result.add(
                when {
                    known != null -> Triple(tile.key, known.title, known.artist)
                    track != null -> Triple(tile.key, track.title, track.artists)
                    else -> Triple(tile.key, SongTags.fallbackTitle(tile.key), "")
                }
            )
        }
        for (song in library.all) {
            if (seen.add(song.key)) result.add(Triple(song.key, song.title, song.artist))
        }
        return result
    }

    /** Pone la canción elegida en el buscador; si era una guardada sin cargar, la carga antes. */
    fun pickSearchResult(key: String) {
        searchQuery = ""
        playSaved(key)
    }

    /** Pone una de «Tus canciones», cargándola antes si no estaba en el mosaico. */
    private fun playSaved(key: String) {
        if (key !in tileByKey) {
            library[key]?.let { saved ->
                if (saved.isOnline) OnlineSongs.register(saved.toTrack()) else SongTags.rememberName(key, saved.title)
            }
            addToPlaylist(listOf(key))
            if (playlist.current == key && isPlaying) return   // era la primera de la lista y ya ha empezado a sonar
        }
        selectSong(key)
    }

    // ─────────────────────── Pestañas: artistas y géneros ───────────────────────

    fun showSection(section: Section) {
        closePreview()   // si se estaba probando una del momento
        this.section = section
        openCategory = null
        searchQuery = ""
        playlistEditing = false
        syncPlaylistMosaic()
        applyView()
    }

    /** Abre un artista, un género, una playlist o una playlist del momento (null: vuelve a las tarjetas). */
    fun openCategory(name: String?) {
        closePreview()   // si se estaba probando una del momento
        openCategory = name
        playlistEditing = false
        if (section == Section.Trending) name?.let { trending[it] }?.let(::registerTrending)
        syncPlaylistMosaic()
    }

    /** Lee título y artista de las canciones nuevas y las clasifica por género con Deezer. */
    private fun classify(keys: List<String>) {
        val fresh = keys.distinct().filter { it !in meta }
        if (fresh.isEmpty()) return
        viewModelScope.launch {
            // Solo etiquetas, sin carátula, y fuera del hilo principal.
            val tags = withContext(Dispatchers.IO) { fresh.map { it to SongTags.read(context, it) } }
            var newLocal = false
            for ((key, info) in tags) {
                val track = OnlineSongs.tryGet(key)
                if (track != null) {
                    // Sin la marca de YouTube y solo el primer artista, para agrupar y buscar en Deezer.
                    meta[key] = SongMeta(track.title, track.mainArtist)
                } else {
                    meta[key] = SongMeta(info.title, info.artist)
                    localSongs[OnlineSongs.matchKey(info.artist, info.title)] = key
                    library.describe(key, info.title, info.artist)
                    newLocal = true
                }
                pending.addLast(key)
            }
            library.save()
            if (newLocal) removeOnlineDuplicates()
            runClassification()
        }
    }

    private suspend fun runClassification() {
        if (classifying) return   // el bucle que ya está en marcha se encargará también de estas
        classifying = true
        var done = 0
        try {
            while (pending.isNotEmpty()) {
                catalogStatus = "Clasificando con Deezer… $done/${done + pending.size}"
                val key = pending.first()
                meta[key]?.let { info ->
                    val genre = catalog.getGenre(info.artist, info.title)
                    // Puede haberse borrado mientras se consultaba.
                    meta[key]?.let { meta[key] = it.copy(genre = genre, classified = true) }
                }
                pending.removeFirst()
                if (++done % 25 == 0) catalog.save()
            }
            catalogStatus = ""
        } catch (_: CatalogUnavailableException) {
            // Las que faltan se quedan en la cola y se reintentan al añadir más canciones.
            catalogStatus = "Sin conexión con Deezer: faltan ${pending.size} por clasificar"
        } finally {
            classifying = false
            catalog.save()
        }
    }

    /** Las tarjetas de la pestaña abierta: artistas por orden alfabético, géneros de más a menos canciones. */
    fun categories(): List<Category> {
        val all = meta.values.toList()
        return if (section == Section.Artists) {
            all.groupBy { it.artist.lowercase() }.values
                .map { group -> Category(group[0].artist, group.size, artistPictures[group[0].artist], group[0].artist) }
                .sortedWith { a, b -> collator.compare(a.name, b.name) }
        } else {
            all.filter { it.classified }.groupBy { it.genreName.lowercase() }.values
                .map { group ->
                    // Deezer no tiene foto para los subgéneros ("Pop latino", "Flamenco"): se usa la del
                    // artista con más canciones de ese género.
                    val picture = group[0].genre?.picture
                    val topArtist = if (picture != null || group[0].genreName == UNCLASSIFIED) null
                    else group.groupingBy { it.artist }.eachCount().maxBy { it.value }.key
                    Category(group[0].genreName, group.size, picture ?: topArtist?.let { artistPictures[it] }, topArtist)
                }
                .sortedWith(
                    compareBy<Category> { it.name == UNCLASSIFIED }.thenByDescending { it.count }.thenBy { it.name }
                )
        }
    }

    /** Pide a Deezer la foto de un artista la primera vez que se va a ver su tarjeta. */
    fun requestArtistPicture(artist: String?) {
        if (artist == null || artist == SongTags.UNKNOWN_ARTIST || !picturesRequested.add(artist)) return
        viewModelScope.launch { artistPictures[artist] = catalog.getArtistPicture(artist) }
    }

    /** Canciones de un artista o de un género, por título. */
    fun categorySongs(name: String): List<Pair<String, SongMeta>> {
        val artists = section == Section.Artists
        return meta.entries
            .filter { (_, m) -> (if (artists) m.artist else m.genreName).equals(name, ignoreCase = true) && (artists || m.classified) }
            .map { it.key to it.value }
            .sortedWith { a, b -> collator.compare(a.second.title, b.second.title) }
    }

    // ───────────────────────────── Vista mosaico ─────────────────────────────

    fun toggleMosaicView() = showMosaic(!mosaicView)

    private fun showMosaic(mosaic: Boolean) {
        mosaicView = mosaic
        applyView()
    }

    /**
     * Entra o sale del modo edición: con él activo las portadas se mueven (manteniéndolas pulsadas) y
     * cambian de tamaño (con el tirador de su esquina).
     */
    fun editMosaic(editing: Boolean) {
        isEditing = editing
    }

    /** El mosaico solo se ve en la pestaña Canciones con la vista mosaico elegida. */
    val mosaicVisible: Boolean get() = section == Section.Songs && mosaicView

    /** La vista original (carátula grande) solo se ve en Canciones sin la vista mosaico. */
    val singleViewVisible: Boolean get() = playerVisible && section == Section.Songs && !mosaicView

    private fun applyView() {
        // Solo se edita el mosaico: al salir de él se deja la edición.
        if (!mosaicVisible && isEditing) editMosaic(false)
        // En la vista original suena el vídeo de la canción; fuera de ella, el .mp3 por donde iba
        // (las de Spotify y YouTube Music, su vídeo oculto).
        updateSongSource()
    }

    /**
     * Crea o quita portadas para que el mosaico coincida con la lista de reproducción: en orden
     * alfabético o en el que haya elegido el usuario arrastrándolas.
     */
    private fun syncMosaic() {
        val songs = arrangement.arrange(playlist.songList.toList())
        val present = songs.toHashSet()
        tileByKey.keys.retainAll(present)
        val ordered = songs.mapIndexed { i, key ->
            val tile = tileByKey.getOrPut(key) { Tile(key) }
            // Sin tamaño elegido, una de cada seis es grande.
            tile.baseSpan = arrangement.spanOf(key) ?: if (i % 6 == 0) 2 else 1
            tile
        }
        tiles.clear()
        tiles.addAll(ordered)
        updateLibraryButtons()
        keepRecommendations()
    }

    /** Se ha movido o cambiado de tamaño una portada: se guarda cómo ha quedado el mosaico. */
    fun rememberArrangement() {
        arrangement.remember(tiles.map { it.key to it.baseSpan })
    }

    /** Pone la portada [tile] en el sitio de [target]; las de en medio corren un puesto. */
    fun moveTileBefore(tile: Tile, target: Tile) {
        val to = tiles.indexOf(target)
        if (to < 0 || !tiles.remove(tile)) return
        tiles.add(to, tile)
    }

    // ─────────────────────────────── Favoritos y playlists ───────────────────────────────
    // Como en Windows: Favoritos (el corazón de los controles) y playlists propias, que se ven como
    // mosaico o como lista; mantener pulsada una canción abre el menú para ponerla o quitarla.

    /** Sube cada vez que cambian Favoritos o las playlists: lo que lo lee se redibuja. */
    var listsRevision by mutableIntStateOf(0)
        private set

    private fun listsChanged() {
        listsRevision++
    }

    fun userPlaylists(): List<UserPlaylist> {
        listsRevision
        return userLists.all.toList()
    }

    fun userPlaylist(id: String?): UserPlaylist? {
        listsRevision
        return id?.let { userLists[it] }
    }

    fun isFavorite(key: String?): Boolean {
        listsRevision
        return key != null && userLists.isFavorite(key)
    }

    /** Canción cuyo menú (Favoritos y playlists) está abierto, o null. */
    var songMenuKey by mutableStateOf<String?>(null)

    fun toggleFavorite(key: String) {
        keepInLibrary(key)
        val favorite = userLists.toggleFavorite(key)
        afterListChanged(UserPlaylists.FAVORITES_ID, listOf(key), favorite)
        val title = describeSong(key).first
        showStatus(if (favorite) "♥  «$title» está en Favoritos" else "«$title» ya no está en Favoritos")
    }

    /** Pone o quita una canción de una playlist. */
    fun setInList(id: String, key: String, add: Boolean) {
        val list = userLists[id] ?: return
        if (add) keepInLibrary(key)
        val changed = if (add) userLists.add(id, listOf(key)) else userLists.remove(id, listOf(key))
        if (changed == 0) return
        afterListChanged(id, listOf(key), add)
        val title = describeSong(key).first
        showStatus(if (add) "«$title» añadida a «${list.name}»" else "«$title» quitada de «${list.name}»")
    }

    /**
     * Tras poner o quitar canciones de una playlist. Si es la que se está escuchando, entran o salen
     * también del mosaico (la que suena sigue sonando).
     */
    private fun afterListChanged(id: String, keys: List<String>, added: Boolean) {
        val list = userLists[id]
        if (sessionListId == id && list != null) {
            if (added) {
                loadingSession = true
                try {
                    playlist.setCustomOrder(list.songs.toList())
                    addToPlaylist(prepareKeys(keys))
                } finally {
                    loadingSession = false
                }
            } else {
                val gone = keys.filter { it != playlist.current }
                if (playlist.remove(gone) > 0) {
                    forgetLoaded(gone)
                    syncMosaic()
                    updatePosition()
                }
            }
        }
        listsChanged()
        syncPlaylistMosaic()
    }

    /**
     * Una canción que no está en «Tus canciones» (de una playlist del momento) se guarda allí al
     * ponerla en Favoritos o en una playlist, para que siga disponible cuando la lista cambie.
     */
    private fun keepInLibrary(key: String) {
        val track = OnlineSongs.tryGet(key) ?: return
        if (key in library) return
        library.add(listOf(SavedSong.fromTrack(track)))
        updateLibraryButtons()
    }

    /**
     * Las que se pueden poner, en el mismo orden: las de Spotify y YouTube Music se recuperan de «Tus
     * canciones» y de los .mp3 hace falta poder abrirlos.
     */
    private fun prepareKeys(keys: List<String>): List<String> {
        val available = availability()
        return keys.filter { key ->
            val saved = library[key]
            when {
                key in tileByKey -> true
                OnlineSongs.isOnline(key) -> {
                    if (OnlineSongs.tryGet(key) == null) {
                        if (saved == null) return@filter false
                        OnlineSongs.register(saved.toTrack())
                    }
                    true
                }
                available(key) -> {
                    saved?.let { SongTags.rememberName(key, it.title) }
                    true
                }
                else -> false
            }
        }
    }

    /** Cuáles de [keys] se pueden poner (para atenuar las demás en el detalle de una playlist). */
    fun availableKeys(keys: List<String>): Set<String> = prepareKeys(keys).toHashSet()

    /** Título y artista que se conocen de una canción, esté cargada o no. */
    fun describeSong(key: String): Pair<String, String> {
        meta[key]?.let { return it.title to it.artist }
        library[key]?.takeIf { it.title.isNotEmpty() }?.let { return it.title to it.artist }
        OnlineSongs.tryGet(key)?.let { return it.title to it.artists }
        return SongTags.fallbackTitle(key) to ""
    }

    /** Olvida lo leído de canciones que salen del mosaico (la que suena, solo si se indica). */
    private fun forgetLoaded(keys: Collection<String>, keepCurrent: Boolean = true) {
        val gone = keys.toHashSet()
        if (keepCurrent) playlist.current?.let(gone::remove)
        gone.forEach { meta.remove(it) }
        localSongs.entries.removeAll { it.value in gone }
    }

    // ── Escuchar solo una playlist (propia o del momento) ──

    /** Playlist propia o del momento que se está escuchando (solo sus canciones), o null. */
    var sessionListId by mutableStateOf<String?>(null)
        private set
    var sessionTrendingId by mutableStateOf<String?>(null)
        private set
    private var loadingSession = false

    val sessionName: String? get() = userPlaylist(sessionListId)?.name ?: sessionTrendingId?.let { trending[it]?.name }

    /**
     * Deja en el mosaico y en la lista de reproducción solo [keys] y empieza a sonar [startWith] (o la
     * primera; con el aleatorio, una al azar). Sin aleatorio suenan en el orden de [order].
     */
    private fun loadSession(keys: List<String>, order: List<String>, startWith: String?) {
        editMosaic(false)
        stop()
        val keep = keys.toHashSet()
        forgetLoaded(playlist.songList.filter { it !in keep }, keepCurrent = false)
        playlist.clear()
        loadingSession = true
        try {
            playlist.setCustomOrder(order)
            addToPlaylist(keys, startWith)
        } finally {
            loadingSession = false
        }
    }

    /** Suena la playlist [id], desde [startWith]; con [goToSongs] se pasa al mosaico con sus canciones. */
    fun playUserList(id: String, startWith: String? = null, goToSongs: Boolean = false) {
        val list = userLists[id] ?: return
        val keys = prepareKeys(list.songs.toList())
        if (keys.isEmpty()) {
            showStatus(
                if (list.songs.isEmpty()) "«${list.name}» está vacía: añádele canciones primero"
                else "Ninguna canción de «${list.name}» se puede poner (¿se han movido los .mp3?)"
            )
            return
        }
        sessionTrendingId = null
        sessionListId = id
        loadSession(keys, list.songs.toList(), startWith)
        val missing = list.songs.size - keys.size
        showStatus("Escuchando «${list.name}»: ${songs(keys.size)}" + if (missing > 0) " ($missing ya no se pueden abrir)" else "")
        if (goToSongs) showSection(Section.Songs)
    }

    /** Pulsar una canción de una playlist: si ya suena esa playlist salta a ella; si no, la carga empezando por ella. */
    fun playFromList(id: String, key: String) {
        if (sessionListId == id && key in tileByKey) selectSong(key) else playUserList(id, key)
    }

    /** «Ver todas»: vuelven al mosaico todas las canciones guardadas, sin cortar la que suena. */
    fun showAllSongs() {
        leaveSession()
        loadLibrary()
    }

    private fun leaveSession() {
        sessionListId = null
        sessionTrendingId = null
        playlist.setCustomOrder(null)
    }

    // ── Cuadro del nombre (nueva playlist o renombrar) ──

    /** Cuadro abierto: [renamingId] null si es una playlist nueva; [songKey], la canción que entra en ella. */
    data class NameDialog(val renamingId: String?, val songKey: String?)

    var nameDialog by mutableStateOf<NameDialog?>(null)
        private set
    var nameText by mutableStateOf("")
    var nameError by mutableStateOf("")
        private set

    fun openNameDialog(renamingId: String? = null, songKey: String? = null) {
        songMenuKey = null
        nameText = renamingId?.let { userLists[it]?.name }.orEmpty()
        nameError = ""
        nameDialog = NameDialog(renamingId, songKey)
    }

    fun closeNameDialog() {
        nameDialog = null
    }

    fun saveNameDialog() {
        val dialog = nameDialog ?: return
        val name = nameText.trim()
        userLists.checkName(name, dialog.renamingId)?.let {
            nameError = it
            return
        }
        nameDialog = null
        if (dialog.renamingId != null) {
            userLists.rename(dialog.renamingId, name)
            listsChanged()
            showStatus("Playlist renombrada: «$name»")
            return
        }
        val list = userLists.create(name)
        dialog.songKey?.let { key ->
            keepInLibrary(key)
            userLists.add(list.id, listOf(key))
        }
        listsChanged()
        showStatus(dialog.songKey?.let { "«${describeSong(it).first}» añadida a la nueva playlist «$name»" } ?: "Playlist «$name» creada")
        if (section == Section.Playlists) openCategory(list.id)
        openPickDialog(list.id)   // una playlist nueva se llena al momento
    }

    /** Playlist que se va a borrar (se pregunta antes), o null. */
    var confirmDeleteList by mutableStateOf<String?>(null)

    fun deleteList(id: String) {
        confirmDeleteList = null
        val list = userLists[id] ?: return
        userLists.delete(id)
        if (sessionListId == id) leaveSession()   // lo que suena sigue sonando
        if (openCategory == id) openCategory(null)
        listsChanged()
        showStatus("Playlist «${list.name}» borrada")
    }

    // ── Panel Añadir canciones (con casillas y la carátula de cada una) ──

    var pickListId by mutableStateOf<String?>(null)
        private set
    var pickRows by mutableStateOf<List<SavedSong>>(emptyList())
        private set
    val pickChecked = mutableStateMapOf<String, Boolean>()
    var pickFilter by mutableStateOf("")

    fun openPickDialog(id: String) {
        val list = userLists[id] ?: return
        val available = availability()
        // Las que ya tiene no salen, ni los .mp3 que ya no se pueden abrir.
        val rows = library.all.filter { it.key !in list && available(it.key) }
        // Para sus carátulas, las de Spotify y YouTube Music tienen que estar registradas.
        rows.forEach { song -> if (song.isOnline && OnlineSongs.tryGet(song.key) == null) OnlineSongs.register(song.toTrack()) }
        pickRows = rows
        pickChecked.clear()
        pickFilter = ""
        pickListId = id
    }

    /** Las que deja el filtro (por título o artista, sin mayúsculas ni tildes). */
    fun visiblePickRows(): List<SavedSong> {
        val query = fold(pickFilter.trim())
        return if (query.isEmpty()) pickRows else pickRows.filter { fold(it.title).contains(query) || fold(it.artist).contains(query) }
    }

    fun togglePickVisible() {
        val visible = visiblePickRows()
        val select = visible.any { pickChecked[it.key] != true }
        visible.forEach { pickChecked[it.key] = select }
    }

    val pickedCount: Int get() = pickChecked.count { it.value }

    fun closePickDialog() {
        pickListId = null
        pickRows = emptyList()
        pickChecked.clear()
    }

    fun confirmPick() {
        val id = pickListId ?: return
        val list = userLists[id] ?: return
        val keys = pickRows.filter { pickChecked[it.key] == true }.map { it.key }
        closePickDialog()
        val added = userLists.add(id, keys)
        if (added == 0) return
        afterListChanged(id, keys, added = true)
        showStatus("${songs(added)} añadida${if (added == 1) "" else "s"} a «${list.name}»")
    }

    // ── Una playlist en vista mosaico (sus portadas se mueven y se agrandan con «Editar») ──

    val playlistTiles = mutableStateListOf<Tile>()
    private var playlistTilesId: String? = null
    var playlistEditing by mutableStateOf(false)
        private set

    fun editPlaylist(editing: Boolean) {
        playlistEditing = editing
    }

    val playlistMosaic = MosaicModel(
        tiles = playlistTiles,
        isEditing = { playlistEditing },
        activeKey = { null },
        onSelect = { key -> playlistTilesId?.let { playFromList(it, key) } },
        onLongPress = { songMenuKey = it },
        onMove = { tile, target ->
            val to = playlistTiles.indexOf(target)
            if (to >= 0 && playlistTiles.remove(tile)) playlistTiles.add(to, tile)
        },
        onRemember = ::rememberPlaylistLayout,
        bottomBar = false,
    )

    fun setListView(id: String, listView: Boolean) {
        userLists.setListView(id, listView)
        playlistEditing = false
        listsChanged()
        syncPlaylistMosaic()
    }

    /**
     * Pone en el mosaico de la playlist abierta sus portadas, en su orden y con sus tamaños. Si son las
     * mismas que ya hay no se toca nada (así no se deshace lo que se está colocando).
     */
    private fun syncPlaylistMosaic() {
        val list = openCategory?.let { userLists[it] }?.takeIf { section == Section.Playlists && !it.listView }
        if (list == null) {
            playlistTiles.clear()
            playlistTilesId = null
            playlistEditing = false
            return
        }
        val keys = prepareKeys(list.songs.toList())
        val current = playlistTiles.map { it.key }.toHashSet()
        if (playlistTilesId == list.id && keys.size == current.size && keys.all { it in current }) return
        val old = if (playlistTilesId == list.id) playlistTiles.associateBy { it.key } else emptyMap()
        playlistTilesId = list.id
        val tiles = keys.mapIndexed { i, key ->
            // Sin tamaño elegido, una de cada seis es grande (como en el mosaico de siempre).
            (old[key] ?: Tile(key)).also { it.baseSpan = list.spans[key] ?: if (i % 6 == 0) 2 else 1 }
        }
        playlistTiles.clear()
        playlistTiles.addAll(tiles)
    }

    /** Se ha movido o agrandado una portada: el orden del mosaico pasa a ser el de la playlist. */
    private fun rememberPlaylistLayout() {
        val id = playlistTilesId ?: return
        userLists.saveLayout(id, playlistTiles.map { it.key }, playlistTiles.associate { it.key to it.baseSpan })
        if (sessionListId == id) {
            userLists[id]?.let { playlist.setCustomOrder(it.songs.toList()) }   // si está sonando, vale ya
            updatePosition()
        }
        listsChanged()
    }

    /** Desde el menú principal se puede ir a las playlists o a las del momento aunque no haya nada cargado. */
    fun showSectionFromStart(section: Section) {
        playerVisible = true
        showSection(section)
    }

    // ─────────────────────────────── Buscar en YouTube ───────────────────────────────

    /** Lo que se ve en el buscador: una búsqueda, o las canciones de un álbum o de un artista. */
    class YouTubePage(val title: String, val found: YouTubeFound, val status: String, val isArtist: Boolean = false) {
        /** En un artista: sus álbumes (si no, sus canciones). */
        var showAlbums by mutableStateOf(isArtist && found.tracks.isEmpty())

        /** Por dónde iba, para volver al mismo sitio al salir de un álbum. */
        val scroll = LazyListState()
    }

    var youTubeOpen by mutableStateOf(false)
        private set
    var youTubeQuery by mutableStateOf("")
    var youTubeKind by mutableStateOf(YouTubeSearchKind.Songs)   // la pestaña elegida
        private set
    /** La búsqueda y, encima, los álbumes y artistas que se van abriendo; «atrás» quita el último. */
    val youTubePages = mutableStateListOf<YouTubePage>()
    var youTubeStatus by mutableStateOf("")
        private set
    var youTubeError by mutableStateOf(false)
        private set
    var youTubeBusy by mutableStateOf(false)
        private set
    private var youTubeVersion = 0   // descarta resultados de una búsqueda anterior que llegan tarde
    // Lo ya buscado con el mismo texto en cada pestaña: al volver a una no se espera otra vez.
    private val youTubeFound = HashMap<YouTubeSearchKind, YouTubePage>()
    private var youTubeFoundText = ""

    /** Abre el panel; con texto, busca (o lee el enlace) al momento. */
    fun openYouTube(query: String? = null) {
        searchQuery = ""
        closePreview()   // si se estaba probando una del momento
        youTubeOpen = true
        if (!query.isNullOrBlank()) {
            youTubeQuery = query.trim()
            searchYouTube()
        }
    }

    /** Se cierra; la búsqueda se queda para cuando se vuelva a abrir. */
    fun closeYouTube() {
        youTubeVersion++
        youTubeBusy = false
        youTubeOpen = false
        closePreview()
    }

    /** El botón «atrás»: sale del álbum o del artista y, si no hay ninguno abierto, cierra el panel. */
    fun backInYouTube() {
        if (youTubePages.size < 2) {
            closeYouTube()
            return
        }
        youTubeVersion++   // si se estaba abriendo otro, se descarta
        youTubeBusy = false
        stopPreview()
        youTubePages.removeAt(youTubePages.lastIndex)
        showYouTubeStatus(youTubePages.last().status)
    }

    /** Cambia de pestaña y repite la búsqueda escrita (o enseña la de antes, si es la misma). */
    fun setYouTubeTab(kind: YouTubeSearchKind) {
        if (youTubeKind == kind) return
        youTubeKind = kind
        val text = youTubeQuery.trim()
        if (text.isEmpty() || YouTubeMusicLibrary.videoIdFromLink(text) != null) return
        val known = youTubeFound[kind]
        if (text == youTubeFoundText && known != null) {
            youTubeVersion++
            youTubeBusy = false
            showYouTubeSearch(known)
        } else {
            searchYouTube()
        }
    }

    private fun showYouTubeStatus(text: String, error: Boolean = false) {
        youTubeStatus = text
        youTubeError = error
    }

    /** Enseña una búsqueda, cerrando los álbumes y artistas que estuvieran abiertos. */
    private fun showYouTubeSearch(page: YouTubePage) {
        stopPreview()
        youTubePages.clear()
        youTubePages.add(page)
        showYouTubeStatus(page.status)
    }

    /**
     * Lo escrito puede ser el enlace de un vídeo (se lee ese vídeo), el de una lista o un álbum (se abre
     * el cuadro de listas) o el texto que se busca.
     */
    fun searchYouTube() {
        val text = youTubeQuery.trim()
        if (text.isEmpty()) return
        val version = ++youTubeVersion
        val kind = youTubeKind
        val videoId = YouTubeMusicLibrary.videoIdFromLink(text)
        if (videoId == null) {
            OnlineSongs.parseLink(text)?.let { link ->
                closeYouTube()
                openListDialog(link.source, text)
                addList()
                return
            }
        }
        youTubeBusy = true
        showYouTubeStatus(if (videoId != null) "Leyendo el vídeo…" else "Buscando «$text» en YouTube…")
        viewModelScope.launch {
            val page = try {
                if (videoId != null) {
                    YouTubePage("", YouTubeFound(listOf(YouTubeMusicLibrary.loadVideo(videoId)), emptyList(), null), "Vídeo del enlace:")
                } else {
                    val found = YouTubeMusicLibrary.search(text, kind)
                    YouTubePage(
                        "", found,
                        when {
                            found.count == 0 -> "YouTube no ha encontrado nada para «$text»."
                            found.corrected != null -> "No hay nada para «$text». Lo más parecido: «${found.corrected}»"
                            else -> ""
                        },
                    )
                }
            } catch (e: ListImportException) {
                if (version == youTubeVersion) {
                    youTubeBusy = false
                    showYouTubeStatus(e.message ?: "", error = true)
                }
                return@launch
            }
            if (version != youTubeVersion) return@launch   // mientras tanto se ha buscado otra cosa o se ha cerrado
            youTubeBusy = false
            if (videoId == null) {
                if (text != youTubeFoundText) youTubeFound.clear()
                youTubeFoundText = text
                youTubeFound[kind] = page
            }
            showYouTubeSearch(page)
        }
    }

    /** Abre un álbum o un artista de los resultados: sus canciones (y los álbumes del artista). */
    fun openYouTubeCollection(item: YouTubeCollection) {
        val version = ++youTubeVersion
        youTubeBusy = true
        showYouTubeStatus("Abriendo «${item.title}»…")
        viewModelScope.launch {
            val found = try {
                if (item.isArtist) YouTubeMusicLibrary.loadArtist(item.id)
                else YouTubeFound(YouTubeMusicLibrary.load("album", item.id).tracks, emptyList(), null)
            } catch (e: ListImportException) {
                if (version == youTubeVersion) {
                    youTubeBusy = false
                    showYouTubeStatus(e.message ?: "", error = true)
                }
                return@launch
            }
            if (version != youTubeVersion) return@launch
            youTubeBusy = false
            stopPreview()
            val page = YouTubePage(item.title, found, if (item.isArtist) "" else item.detail, item.isArtist)
            youTubePages.add(page)
            showYouTubeStatus(page.status)
        }
    }

    fun showArtistAlbums(albums: Boolean) {
        stopPreview()
        youTubePages.lastOrNull()?.showAlbums = albums
    }

    /** El .mp3 cargado que es esta misma canción, si lo hay (entonces no hace falta guardarla). */
    fun ownedMp3(track: OnlineTrack): String? = localSongs[OnlineSongs.matchKey(track.artists, track.title)]

    fun isSaved(key: String): Boolean {
        libraryCount   // para redibujar el botón cuando se guarda
        return key in library
    }

    /** Guarda la canción en «Tus canciones» y la pone en el mosaico, sin ponerla a sonar. */
    fun saveTrack(track: OnlineTrack) {
        val key = track.key
        OnlineSongs.register(track)
        library.add(listOf(SavedSong.fromTrack(track)))
        updateLibraryButtons()
        // Con el mosaico vacío no se carga: empezaría a sonar sola. Queda en «Tus canciones».
        if (playlist.count > 0 && key !in tileByKey) addToPlaylist(listOf(key))
        val text = "«${track.title}» se ha guardado en «Tus canciones»"
        showStatus(text, track.source)
        if (youTubeOpen) showYouTubeStatus(text)
    }

    // ─────────────── Probar una canción del buscador o del momento ───────────────
    // Usa su propio vídeo oculto: no toca la lista de reproducción ni «Tus canciones». Mientras tanto
    // la música que sonaba se queda en pausa, y vuelve al cerrar el buscador o la playlist.

    /** Clave de la canción que se está probando. */
    var previewKey by mutableStateOf<String?>(null)
        private set
    var previewPlaying by mutableStateOf(false)
        private set
    var previewTime by mutableFloatStateOf(0f)
        private set
    /** 0 mientras no ha empezado a sonar. */
    var previewDuration by mutableFloatStateOf(0f)
        private set
    /** Se reutiliza de una fila a otra; se libera al cerrar el buscador. */
    var previewVideo by mutableStateOf<YouTubeVideo?>(null)
        private set
    /** Ya se ve la imagen del vídeo (hasta entonces se tapa con la portada). */
    var previewVideoReady by mutableStateOf(false)
        private set
    private var previewAlternatives = false   // ya se han buscado otros vídeos de la canción
    private var previewSeeking = false
    private var resumeAfterPreview = false    // sonaba música antes de probar

    fun togglePreview(track: OnlineTrack) {
        if (previewKey != track.key) {
            startPreview(track)
            return
        }
        if (previewPlaying) {
            pausePreview()
        } else {
            pauseForPreview()
            previewPlaying = true
            previewVideo?.play()
        }
    }

    /** También al dejar la app: lo que se prueba no sigue sonando en segundo plano. */
    fun pausePreview() {
        if (!previewPlaying) return
        previewPlaying = false
        previewVideo?.pause()
    }

    /** Mientras se arrastra la barra manda el dedo; al soltarla se salta a ese segundo. */
    fun seekPreview(seconds: Float, finished: Boolean) {
        previewTime = seconds
        previewSeeking = !finished
        if (finished) previewVideo?.seek(seconds.toDouble())
    }

    /** No suenan dos cosas a la vez: la música se pausa y se recuerda para seguir después. */
    private fun pauseForPreview() {
        if (!isPlaying) return
        pause()
        resumeAfterPreview = true
    }

    private fun startPreview(track: OnlineTrack) {
        pauseForPreview()
        previewSeeking = false
        previewTime = 0f
        previewDuration = 0f
        previewVideoReady = false
        previewVideo?.hold()   // la anterior no vuelve a sonar mientras se busca y se carga esta
        previewVideo?.play()
        previewTrack = track
        previewKey = track.key
        previewPlaying = true
        // Las de YouTube Music traen su vídeo; el de las de Spotify hay que buscarlo.
        val own = YouTubeMusicLibrary.videoId(track.key)
        previewAlternatives = own == null   // ya vienen varios: no hay más que buscar
        viewModelScope.launch {
            val ids = if (own != null) listOf(own) else YouTubeLinks.findVideos(track.key, track.mainArtist, track.title)
            if (previewKey != track.key) return@launch   // mientras tanto se ha probado otra o se ha cerrado
            val current = previewVideo
            when {
                ids.isEmpty() -> previewFailed(track)
                current != null -> current.load(ids, 0.0)
                else -> try {
                    val video = createPreviewVideo()
                    previewVideo = video
                    video.start(ids, 0.0)
                    if (!previewPlaying) video.pause()   // se ha pausado mientras se buscaba
                } catch (_: Exception) {
                    stopPreview()   // el móvil no tiene WebView
                    showPreviewError("Para escuchar las canciones hace falta «Android System WebView».")
                }
            }
        }
    }

    private fun previewFailed(track: OnlineTrack) {
        stopPreview()
        showPreviewError("«${track.title}» no se puede escuchar aquí")
        // Si la había puesto AutoPlay se pasa a la siguiente, pero no sin fin si no se puede con ninguna.
        if (newSongAuto && newSong === track && ++newSongsFailed < MAX_NEW_SONGS_FAILED) playNextNewSong(track)
    }

    /** En el buscador o, si se está probando una del momento, en el aviso de siempre. */
    private fun showPreviewError(text: String) {
        if (newSong != null) newSongError = text
        else if (youTubeOpen) showYouTubeStatus(text, error = true) else showStatus(text, OnlineSource.YouTubeMusic)
    }

    /** Se pone música en el reproductor: la prueba se calla y ya no hay nada que reanudar. */
    private fun yieldPreview() {
        advanceAfterNewSong = false
        resumeAfterPreview = false
        stopPreview()
    }

    private var previewTrack: OnlineTrack? = null

    private fun createPreviewVideo(): YouTubeVideo {
        val video = YouTubeVideo(context)
        video.onProgress = { time, total ->
            if (previewVideo === video && previewKey != null && total > 0) {
                previewDuration = total.toFloat()
                if (!previewSeeking) previewTime = time.toFloat()
            }
        }
        video.onPlaying = {
            if (previewVideo === video && previewKey != null) {
                previewVideoReady = true
                newSongsFailed = 0
            }
        }
        video.onEnded = {
            if (previewVideo === video) {
                val wasPlaying = previewPlaying
                previewPlaying = false   // ▶ la vuelve a poner desde el principio
                newSong?.let { if (wasPlaying && previewKey == it.key) playNextNewSong(it) }
            }
        }
        video.onUnavailable = {
            if (previewVideo === video) previewTrack?.let { tryOtherPreview(video, it) }
        }
        return video
    }

    /** Su vídeo no se puede ver fuera de YouTube: se prueba con otros de la misma canción, como al reproducirla. */
    private fun tryOtherPreview(video: YouTubeVideo, track: OnlineTrack) {
        val first = !previewAlternatives
        previewAlternatives = true
        viewModelScope.launch {
            val others = if (first) YouTubeLinks.findVideos(track.key, track.mainArtist, track.title).filter { it != track.id } else emptyList()
            if (previewVideo !== video || previewKey != track.key) return@launch   // mientras tanto se ha probado otra o se ha cerrado
            if (others.isNotEmpty()) {
                video.load(others, 0.0)
            } else {
                previewFailed(track)
            }
        }
    }

    /** Para la prueba y deja su fila como estaba. La música no vuelve hasta cerrar el buscador o la playlist. */
    private fun stopPreview() {
        if (previewKey == null) return
        previewKey = null
        previewTrack = null
        previewPlaying = false
        previewVideoReady = false
        previewVideo?.hold()
    }

    /** Al cerrar el buscador o la playlist: se libera el navegador y sigue la música que sonaba. */
    private fun closePreview() {
        val resume = resumeAfterPreview
        resumeAfterPreview = false
        stopPreview()
        val video = previewVideo
        previewVideo = null
        video?.dispose()
        if (resume && !isPlaying) play()
    }

    // ─────────────────────────────── Recomendadas ───────────────────────────────
    // Canciones recomendadas según la que suena, encima de los controles: seis de «Tus canciones» (Tuyas)
    // o seis que aún no se tienen (Nuevas, de la radio de YouTube Music). Una tuya se pone a sonar en su
    // sitio del mosaico; una nueva abre un panel para escucharla, ver su vídeo y guardarla. Con AutoPlay,
    // al terminar una canción se pone sola la primera de las recomendadas.

    private var recommendedFor: String? = null   // la canción para la que se recomienda

    /** Pestaña elegida: Nuevas (si no, Tuyas). */
    var recommendNew by mutableStateOf(false)
        private set
    var ownPicks by mutableStateOf<List<SavedSong>>(emptyList())
        private set
    /** null: aún no se han pedido o no han llegado. */
    var newPicks by mutableStateOf<List<OnlineTrack>?>(null)
        private set
    var newPicksError by mutableStateOf("")
        private set
    private var newPicksJob: Job? = null
    private val recentSongs = mutableListOf<String>()     // las que han sonado, la última al final
    private val heardNewSongs = mutableSetOf<String>()    // nuevas ya probadas (matchKey): no se vuelven a proponer

    /** Al empezar otra canción se recomiendan otras. */
    private fun recommendFor(key: String) {
        if (recommendedFor == key) return
        recommendedFor = key
        recentSongs.remove(key)
        recentSongs.add(key)
        if (recentSongs.size > RECENT_COUNT) recentSongs.removeAt(0)
        ownPicks = pickOwn(key, emptyList())
        newPicksJob?.cancel()
        newPicksJob = null
        newPicks = null
        newPicksError = ""
        if (recommendNew) loadNewPicks()
    }

    /** Han cambiado las canciones: se quitan las borradas y se completan las seis, sin tocar el resto. */
    private fun keepRecommendations() {
        val key = recommendedFor ?: return
        val kept = ownPicks.filter { it.key in library }
        if (kept.size != ownPicks.size || kept.size != RECOMMEND_COUNT) ownPicks = pickOwn(key, kept)
    }

    /**
     * Seis de «Tus canciones»: primero las del mismo artista y las del mismo género, con algo de azar para
     * que no salgan siempre las mismas. Las que acaban de sonar van al final (la última, la que más): si
     * no, AutoPlay estaría siempre entre las mismas dos o tres.
     */
    private fun pickOwn(key: String, kept: List<SavedSong>): List<SavedSong> {
        val (title, artist) = describeRecommended(key)
        val artists = artistKeys(artist)
        val genre = knownGenre(key)
        val ranked = library.all.filter { it.key != key && it !in kept }
            .map { song ->
                val same = artistKeys(song.artist).any { it in artists }
                val recent = recentSongs.indexOf(song.key)
                val score = (if (same) 2.0 else 0.0) + (if (genre != null && knownGenre(song.key) == genre) 2.0 else 0.0) +
                    Math.random() * 1.5 - (if (recent >= 0) 10 + recent * 10 else 0)
                Triple(song, same, score)
            }
            .sortedByDescending { it.third }
        var sameArtist = 0
        val (first, rest) = ranked.partition { !it.second || ++sameArtist <= RECOMMEND_SAME_ARTIST }
        // La misma canción puede estar guardada dos veces (de un single y de un álbum).
        val titles = (kept.map { OnlineSongs.matchKey(it.artist, it.title) } + OnlineSongs.matchKey(artist, title)).toMutableSet()
        val available = availability()   // un .mp3 que ya no está en el móvil no se puede poner
        return kept + (first + rest).asSequence().map { it.first }
            .filter { titles.add(OnlineSongs.matchKey(it.artist, it.title)) && available(it.key) }
            .take(RECOMMEND_COUNT - kept.size)
            // Una guardada que no está cargada aún no se conoce: sin esto no se encuentra su portada.
            .onEach { if (it.isOnline && OnlineSongs.tryGet(it.key) == null) OnlineSongs.register(it.toTrack()) }
    }

    private fun artistKeys(artists: String): Set<String> =
        artists.split(',', '&', ';').map(OnlineSongs::simplify).filter { it.isNotEmpty() }.toSet() - OnlineSongs.simplify(SongTags.UNKNOWN_ARTIST)

    /** Título y todos sus artistas (sin la marca de YouTube). */
    private fun describeRecommended(key: String): Pair<String, String> =
        OnlineSongs.tryGet(key)?.let { it.title to it.artists } ?: describeSong(key)

    /** El género que dijo Deezer al clasificarla, sin volver a preguntar. */
    private fun knownGenre(key: String): Long? {
        val (title, artist) = describeRecommended(key)
        // Las de una lista se clasificaron solo con su primer artista (classify).
        return catalog.knownGenre(if (OnlineSongs.isOnline(key)) artist.substringBefore(',').trim() else artist, title)
    }

    fun showRecommendTab(new: Boolean) {
        recommendNew = new
        if (new && newPicks == null && newPicksJob?.isActive != true) loadNewPicks()   // también para reintentarlo sin conexión
    }

    private fun loadNewPicks() {
        val key = recommendedFor ?: return
        newPicksError = ""
        newPicksJob = viewModelScope.launch {
            delay(500)   // pasando canciones deprisa no se pregunta por cada una
            try {
                // Las etiquetas de un .mp3 recién cargado puede que aún no se hayan leído.
                val (title, artist) = if (OnlineSongs.isOnline(key)) describeRecommended(key)
                else withContext(Dispatchers.IO) { SongTags.read(context, key) }.let { it.title to it.artist }
                val track = OnlineSongs.tryGet(key)
                // Solo el primer artista: con los invitados YouTube no siempre encuentra la canción.
                val found = YouTubeMusicLibrary.recommend(
                    if (artist == SongTags.UNKNOWN_ARTIST) "" else artist.substringBefore(',').trim(), title,
                    YouTubeMusicLibrary.videoId(key), isSong = track?.coverUrl != null,
                )
                newPicks = pickNew(found, listOf(OnlineSongs.matchKey(artist, title)))
            } catch (ex: ListImportException) {
                newPicksError = ex.message ?: ""
            }
        }
    }

    private fun matchKey(track: OnlineTrack) = OnlineSongs.matchKey(track.artists, track.title)

    /** Las seis primeras que ni se tienen, ni se han probado ya, ni están en [except]. */
    private fun pickNew(found: List<OnlineTrack>, except: List<String>): List<OnlineTrack> {
        val known = library.all.mapTo(HashSet()) { OnlineSongs.matchKey(it.artist, it.title) }
        known += heardNewSongs
        known += except
        return found.filter { it.key !in library && known.add(matchKey(it)) }.take(RECOMMEND_COUNT)
    }

    // ── AutoPlay ──

    /**
     * Ha terminado una de tus canciones: suena la primera recomendada de la pestaña elegida. Si las nuevas
     * no han llegado, o hay algo abierto que su panel taparía, una de las tuyas. false si no hay ninguna.
     */
    private fun playRecommended(): Boolean {
        val busy = !appVisible || !playerVisible || isEditing || playlistEditing || youTubeOpen || confirmDelete || updateConfirm ||
            listOf(message, listDialogSource, deleteRows, songMenuKey, nameDialog, confirmDeleteList, pickListId).any { it != null }
        val track = if (recommendNew && !busy) nextNew(newPicks) else null
        if (track == null) return playNextOwn()
        rewindSong()
        newSongsFailed = 0
        openNewSong(track, auto = true)
        advanceAfterNewSong = true
        return true
    }

    private fun nextNew(picks: List<OnlineTrack>?) = picks?.firstOrNull { it.key !in library && matchKey(it) !in heardNewSongs }

    private fun playNextOwn(): Boolean {
        val available = availability()
        val picks = ownPicks.filter { available(it.key) }
        // Fuera de la app el navegador puede dejar parado el vídeo de las de YouTube y Spotify: si sonaba un
        // .mp3, mejor otro .mp3.
        val song = picks.firstOrNull { appVisible || audioFromVideo || !it.isOnline } ?: picks.firstOrNull() ?: return playNextInList()
        playSaved(song.key)   // sin cambiar de pestaña: puede que se esté mirando otra cosa
        return true
    }

    /** Ha terminado la nueva del panel (o no se puede escuchar): sigue la primera de las otras. */
    private fun playNextNewSong(track: OnlineTrack) {
        viewModelScope.launch {
            morePicksJob?.join()
            // Mientras llegaban se puede haber cerrado el panel, abierto otra o vuelto a poner esta.
            if (!autoPlay || !appVisible || newSong !== track || previewPlaying) return@launch
            nextNew(morePicks)?.let { openNewSong(it, auto = true) }
        }
    }

    /** Una tuya: la app va a ella en tu colección (la pestaña Canciones) y la pone. */
    fun pickOwnRecommendation(key: String) {
        if (section != Section.Songs) showSection(Section.Songs)
        pickSearchResult(key)
    }

    /** La canción nueva abierta en su panel. */
    var newSong by mutableStateOf<OnlineTrack?>(null)
        private set
    /** El panel enseña el vídeo en lugar de la portada. */
    var newSongOriginal by mutableStateOf(false)
        private set
    var newSongError by mutableStateOf("")
        private set
    private var newSongClipSought = false   // ya se ha buscado su videoclip
    /** Las otras nuevas del panel; null: aún no han llegado. */
    var morePicks by mutableStateOf<List<OnlineTrack>?>(null)
        private set
    var morePicksError by mutableStateOf("")
        private set
    private var morePicksJob: Job? = null
    private var newSongAuto = false           // la ha puesto AutoPlay, no el usuario
    private var newSongsFailed = 0
    private var advanceAfterNewSong = false   // la de tu colección ya había terminado: al cerrar suena otra, no la misma

    fun openNewSong(track: OnlineTrack, auto: Boolean = false) {
        stopPreview()   // si se estaba probando una del momento; la música sigue en pausa
        // Al pasar a otra dentro del panel se sigue viendo lo mismo: la portada o el vídeo.
        newSongOriginal = newSongOriginal && newSong != null
        newSong = track
        newSongAuto = auto
        newSongClipSought = false
        newSongError = ""
        heardNewSongs.add(matchKey(track))
        startPreview(track)
        if (newSongOriginal) loadNewSongClip(track)
        loadMorePicks(track)
    }

    /** Otras nuevas para el panel: de la radio de la que se está probando, y distintas de las de fuera. */
    private fun loadMorePicks(track: OnlineTrack) {
        morePicksJob?.cancel()
        morePicks = null
        morePicksError = ""
        morePicksJob = viewModelScope.launch {
            try {
                val found = YouTubeMusicLibrary.recommend(
                    track.mainArtist, track.title, YouTubeMusicLibrary.videoId(track.key), isSong = track.coverUrl != null,
                )
                morePicks = pickNew(found, newPicks.orEmpty().map(::matchKey))
            } catch (ex: ListImportException) {
                morePicksError = ex.message ?: ""
            }
        }
    }

    fun toggleNewSong() {
        newSongError = ""
        newSong?.let(::togglePreview)
    }

    fun toggleNewSongView() {
        newSongOriginal = !newSongOriginal
        val track = newSong ?: return
        if (newSongOriginal && !newSongClipSought) loadNewSongClip(track)
    }

    /** Cambia la imagen fija que trae la canción por su videoclip, si lo tiene, por donde iba. */
    private fun loadNewSongClip(track: OnlineTrack) {
        newSongClipSought = true
        viewModelScope.launch {
            val clip = YouTubeMusicLibrary.findClip(track) ?: return@launch
            if (newSong !== track) return@launch   // mientras se buscaba se ha cerrado o se ha abierto otra
            val video = previewVideo
            if (previewKey != track.key || video == null) {
                newSongClipSought = false   // no estaba sonando: se busca otra vez si se vuelve a pedir
                return@launch
            }
            previewVideoReady = false   // la portada hasta que el videoclip tenga imagen
            video.load(listOf(clip, track.id), previewTime.toDouble())
        }
    }

    /**
     * Cierra el panel, y la música que sonaba sigue por donde iba. Si lo abrió AutoPlay porque ya había
     * terminado, suena la siguiente de las tuyas.
     */
    fun closeNewSong() {
        newSong = null
        morePicksJob?.cancel()
        morePicks = null
        val advance = advanceAfterNewSong && autoPlay
        advanceAfterNewSong = false
        closePreview()
        if (advance && !isPlaying) playNextOwn()
    }

    // ─────────────────────────────── Del momento ───────────────────────────────
    // Las playlists más escuchadas de Spotify, renovadas cada día a las 7:00 (TrendingWorker). Se
    // escuchan con el vídeo de YouTube de cada canción, como las demás de Spotify.

    var trending by mutableStateOf(TrendingPlaylists.load(app))
        private set
    var trendingRefreshing by mutableStateOf(false)
        private set
    var trendingError by mutableStateOf<String?>(null)
        private set
    private val trendingFile = File(app.filesDir, "del-momento.json")
    private var trendingStamp = trendingFile.lastModified()

    init {
        // La actualización de las 7:00 queda programada aunque la app se cierre (si ya lo estaba, no se toca).
        TrendingWorker.schedule(app)
        // Al abrir la app y cada 5 minutos: si el trabajo de las 7:00 ha dejado unas nuevas se leen, y si
        // ya ha pasado la hora y aún no se han renovado (el móvil estaba sin conexión), se renuevan.
        viewModelScope.launch {
            while (true) {
                checkTrending()
                delay(5 * 60_000L)
            }
        }
    }

    private fun checkTrending() {
        val stamp = trendingFile.lastModified()
        if (stamp != trendingStamp && !trendingRefreshing) {
            trendingStamp = stamp
            trending = TrendingPlaylists.load(context)
        }
        if (trending.isStale()) refreshTrending(manual = false)
    }

    fun refreshTrending(manual: Boolean = true) {
        if (trendingRefreshing) return
        trendingRefreshing = true
        viewModelScope.launch {
            try {
                trending = TrendingPlaylists.refresh(context, trending)
                trendingStamp = trendingFile.lastModified()
                trendingError = null
                if (manual) showStatus("Del momento: playlists actualizadas", OnlineSource.Spotify)
            } catch (e: ListImportException) {
                trendingError = e.message
                if (manual) showStatus(e.message ?: "", OnlineSource.Spotify)
            } finally {
                trendingRefreshing = false
            }
        }
    }

    /** La que suena: el .mp3 si ya se tiene esa canción (está entera), si no la de Spotify (con su vídeo). */
    fun trendingPlayKey(song: SavedSong): String = localSongs[OnlineSongs.matchKey(song.artist, song.title)] ?: song.key

    /** Da a conocer sus canciones (para sus portadas, sus vídeos y el menú de Favoritos y playlists). */
    private fun registerTrending(list: TrendingList) {
        list.tracks.forEach { if (OnlineSongs.tryGet(it.key) == null) OnlineSongs.register(it.toTrack()) }
    }

    /**
     * Suena la playlist del momento [id], desde [startWith]. No se guardan en «Tus canciones» (cambian
     * cada día); sí las que se pongan en Favoritos o en una playlist.
     */
    fun playTrending(id: String, startWith: String? = null, goToSongs: Boolean = false) {
        val list = trending[id] ?: return
        registerTrending(list)
        val keys = list.tracks.map(::trendingPlayKey).distinct()
        if (keys.isEmpty()) return
        sessionListId = null
        sessionTrendingId = id
        loadSession(keys, keys, startWith)
        showStatus("Escuchando «${list.name}»: ${songs(keys.size)}", OnlineSource.Spotify)
        if (goToSongs) showSection(Section.Songs)
    }

    fun playFromTrending(id: String, key: String) {
        if (sessionTrendingId == id && key in tileByKey) selectSong(key) else playTrending(id, key)
    }

    /** Copia la playlist tal como está hoy a «Tus playlists» (y sus canciones a «Tus canciones»). */
    fun saveTrending(id: String) {
        val list = trending[id] ?: return
        registerTrending(list)
        val date = SimpleDateFormat("d MMM", Locale.forLanguageTag("es-ES")).format(Date())
        val base = "${list.name} · $date"
        var name = base
        var n = 2
        while (userLists.checkName(name) != null && n < 100) name = "$base (${n++})"
        val keys = list.tracks.map(::trendingPlayKey).distinct()
        library.add(list.tracks.filter { it.key in keys })   // las que no son .mp3 tuyos
        val saved = userLists.create(name)
        userLists.add(saved.id, keys)
        updateLibraryButtons()
        listsChanged()
        showStatus("Guardada en tus playlists como «$name»")
    }

    /** «actualizadas hoy a las 7:00», «ayer a las 7:00» o la fecha. */
    fun trendingWhen(): String? {
        val updated = trending.updated ?: return null
        val spanish = Locale.forLanguageTag("es-ES")
        val hour = SimpleDateFormat("H:mm", spanish).format(Date(updated))
        val day = { t: Long -> SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(t)) }
        val now = System.currentTimeMillis()
        return when (day(updated)) {
            day(now) -> "hoy a las $hour"
            day(now - 24 * 3600_000L) -> "ayer a las $hour"
            else -> "el ${SimpleDateFormat("d 'de' MMMM", spanish).format(Date(updated))} a las $hour"
        }
    }

    // ─────────────────────────────── Actualizar ───────────────────────────────
    // Como en Windows: al abrir la app se mira sin molestar si hay una versión nueva en GitHub; si la
    // hay, sale «Actualizar a la X» (pantalla inicial y menú ⋮). Se descarga el .apk y se abre el
    // instalador de Android, que pide confirmación. La primera vez hay que permitir en Ajustes que
    // Launcherito instale apps.

    val appVersion: String = AppUpdater.currentVersion(app)
    var appUpdate by mutableStateOf<AppUpdate?>(null)        // versión nueva encontrada
        private set
    var updateStatus by mutableStateOf<String?>(null)        // «Buscando…», «Tienes la última versión», errores…
        private set
    var updateProgress by mutableStateOf<Float?>(null)       // de 0 a 1 mientras se descarga
        private set
    var updateConfirm by mutableStateOf(false)               // cuadro «¿Actualizar a la X?»
    private var updateBusy = false
    private var downloadedApk: File? = null                  // ya descargado, por si falta el permiso de instalar

    init {
        viewModelScope.launch { checkForUpdate(quiet = true) }
    }

    /** El botón: busca una versión nueva o, si ya la hay, pregunta si se instala. */
    fun updateButton() {
        if (updateBusy) return
        if (appUpdate != null) updateConfirm = true else viewModelScope.launch { checkForUpdate(quiet = false) }
    }

    private suspend fun checkForUpdate(quiet: Boolean) {
        updateBusy = true
        if (!quiet) updateStatus = "Buscando versiones nuevas…"
        try {
            appUpdate = AppUpdater.check(context)
            updateStatus = when {
                appUpdate != null -> null
                quiet -> updateStatus
                else -> "Tienes la última versión ($appVersion)."
            }
        } catch (e: UpdateException) {
            if (!quiet) updateStatus = e.message   // sin conexión: al abrir la app no se dice nada
        } finally {
            updateBusy = false
        }
    }

    /** «Sí» en el cuadro: descarga el .apk (si no estaba ya) y abre el instalador. */
    fun installUpdate() {
        updateConfirm = false
        val update = appUpdate ?: return
        if (updateBusy) return
        viewModelScope.launch {
            updateBusy = true
            try {
                val apk = downloadedApk?.takeIf { it.exists() } ?: run {
                    updateStatus = "Descargando la ${update.version}…"
                    updateProgress = 0f
                    AppUpdater.download(context, update) { p -> updateProgress = p }
                }
                downloadedApk = apk
                updateProgress = null
                if (!AppUpdater.sameSigner(context, apk)) {
                    // Android no la instalaría encima: dice «conflicto con un paquete existente».
                    updateStatus = "La ${update.version} está firmada con otra clave y Android no deja instalarla encima " +
                        "de esta. Hay que desinstalar Launcherito e instalarla desde GitHub (se pierden las canciones guardadas)."
                    showMessage(updateStatus!!, "No se puede actualizar desde aquí")
                    return@launch
                }
                if (AppUpdater.canInstall(context)) {
                    updateStatus = "Instalando la ${update.version}: confirma en el aviso de Android."
                    AppUpdater.install(context, apk)
                } else {
                    // Una sola vez: Android pide permitir que Launcherito instale apps.
                    updateStatus = "Permite «Instalar apps desconocidas» para Launcherito, vuelve y pulsa otra vez «Actualizar»."
                    AppUpdater.openInstallPermission(context)
                }
            } catch (e: UpdateException) {
                updateProgress = null
                updateStatus = e.message
            } finally {
                updateBusy = false
            }
        }
    }

    /** Si no se puede actualizar desde aquí: la página de la versión en GitHub. */
    fun openUpdatePage() {
        YouTubeLinks.open(context, appUpdate?.pageUrl ?: AppUpdater.RELEASES_PAGE)
    }

    // ─────────────────────────────────── Otros ───────────────────────────────────

    /** Guarda lo pendiente (la app puede cerrarse sin avisar estando en segundo plano). */
    fun saveAll() {
        catalog.save()
        library.save()
    }

    override fun onCleared() {
        player.removeListener(playerListener)
        PlayerHolder.onNext = null
        PlayerHolder.onPrevious = null
        player.stop()
        player.clearMediaItems()
        previewVideo?.dispose()
        disposeSongVideo()
        saveAll()
    }

    companion object {
        private const val MAX_SEARCH_RESULTS = 50
        private const val RECOMMEND_COUNT = 6
        private const val RECOMMEND_SAME_ARTIST = 3   // como mucho del mismo artista, si hay de otros
        private const val MAX_SIMILAR_RESULTS = 8   // las parecidas, cuando nada coincide
        private const val RECENT_COUNT = 30           // las últimas que han sonado, que se recomiendan al final
        private const val MAX_NEW_SONGS_FAILED = 3    // seguidas que AutoPlay se salta porque no se pueden escuchar
        private const val LARGE_TEXT_KEY = "letraGrande"
        private const val AUTO_PLAY_KEY = "autoPlay"

        fun songs(count: Int) = if (count == 1) "1 canción" else "$count canciones"

        /** Texto sin mayúsculas ni tildes y con la misma longitud, para buscar y resaltar lo encontrado. */
        fun fold(text: String): String = buildString(text.length) {
            for (c in text) append(Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0].lowercaseChar())
        }
    }
}
