using System.IO;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Launcherito;

/// <summary>
/// Canciones recomendadas según la que suena, encima de los controles: seis de «Tus canciones» (Tuyas)
/// o seis que aún no se tienen (Nuevas, de la radio de YouTube Music). Una tuya se pone a sonar en su
/// sitio del mosaico; una nueva abre un panel para escucharla, ver su vídeo y guardarla. Con AutoPlay,
/// al terminar una canción se pone sola la primera de las recomendadas.
/// </summary>
public partial class MainWindow
{
    private const int RecommendCount = 6;
    private const int RecommendSameArtist = 3;   // como mucho del mismo artista, si hay de otros
    private const int RecentCount = 30;          // las últimas que han sonado, que se recomiendan al final
    private const int MaxNewSongsFailed = 3;     // seguidas que AutoPlay se salta porque no se pueden escuchar
    private static readonly TimeSpan RecommendDelay = TimeSpan.FromMilliseconds(500);

    private string? _recommendFor;       // la canción para la que se recomienda
    private bool _recommendNew;          // pestaña elegida: Nuevas (si no, Tuyas)
    private List<SavedSong> _ownPicks = [];
    private IReadOnlyList<OnlineTrack>? _newPicks;   // null: aún no se han pedido o no han llegado
    private string _newPicksError = "";
    private bool _newPicksLoading;
    private int _recommendVersion;       // descarta lo que llega de la canción anterior
    private int _recommendCoverVersion;  // lo mismo con las portadas al redibujar

    private PreviewBar? _newSongBar;     // la canción nueva abierta en su panel
    private bool _newSongOriginal;       // el panel enseña el vídeo en lugar de la portada
    private bool _newSongClipSought;     // ya se ha buscado su videoclip
    private IReadOnlyList<OnlineTrack>? _morePicks;   // las otras nuevas del panel; null: aún no han llegado
    private Task _morePicksTask = Task.CompletedTask;
    private bool _newSongAuto;           // la ha puesto AutoPlay, no el usuario
    private int _newSongsFailed;
    private bool _advanceAfterNewSong;   // la de tu colección ya había terminado: al cerrar suena otra, no la misma

    private readonly AppSettings _settings = AppSettings.Load();
    private readonly List<string> _recentSongs = [];       // las que han sonado, la última al final
    private readonly HashSet<string> _heardNewSongs = [];  // nuevas ya probadas (MatchKey): no se vuelven a proponer

    // ───────────────────────────── Elegirlas ─────────────────────────────

    /// <summary>Al empezar otra canción se recomiendan otras.</summary>
    private void RecommendFor(string key)
    {
        if (_recommendFor == key)
            return;
        _recommendFor = key;
        _recentSongs.Remove(key);
        _recentSongs.Add(key);
        if (_recentSongs.Count > RecentCount)
            _recentSongs.RemoveAt(0);
        _recommendVersion++;
        _ownPicks = PickOwn(key, []);
        _newPicks = null;
        _newPicksError = "";
        _newPicksLoading = false;
        if (_recommendNew)
            _ = LoadNewPicksAsync();
        ShowRecommendations();
        RecommendScroll.ScrollToHorizontalOffset(0);
    }

    /// <summary>Han cambiado las canciones: se quitan las borradas y se completan las seis, sin tocar el resto.</summary>
    private void KeepRecommendations()
    {
        if (_recommendFor is not { } key)
            return;
        var kept = _ownPicks.Where(song => _library.Contains(song.Key)).ToList();
        if (kept.Count == _ownPicks.Count && kept.Count == RecommendCount)
            return;
        _ownPicks = PickOwn(key, kept);
        if (!_recommendNew)
            ShowRecommendations();
    }

    /// <summary>
    /// Seis de «Tus canciones»: primero las del mismo artista y las del mismo género, con algo de azar
    /// para que no salgan siempre las mismas. Las que acaban de sonar van al final (la última, la que más):
    /// si no, AutoPlay estaría siempre entre las mismas dos o tres.
    /// </summary>
    private List<SavedSong> PickOwn(string key, List<SavedSong> kept)
    {
        var (_, artist) = DescribeForRecommendations(key);
        var artists = ArtistKeys(artist);
        long? genre = KnownGenre(key);
        var ranked = _library.Songs
            .Where(song => !song.Key.Equals(key, StringComparison.OrdinalIgnoreCase) && !kept.Contains(song))
            .Select(song =>
            {
                bool same = ArtistKeys(song.Artist).Overlaps(artists);
                double score = (same ? 2 : 0) + (genre is not null && KnownGenre(song.Key) == genre ? 2 : 0)
                               + Random.Shared.NextDouble() * 1.5
                               - (_recentSongs.IndexOf(song.Key) is >= 0 and var recent ? 10 + recent * 10 : 0);
                return (Song: song, Same: same, Score: score);
            })
            .OrderByDescending(pick => pick.Score)
            .ToList();
        int sameArtist = 0;
        var first = ranked.Where(pick => !pick.Same || ++sameArtist <= RecommendSameArtist).ToList();
        // La misma canción puede estar guardada dos veces (de un single y de un álbum).
        var titles = kept.Select(song => OnlineSongs.MatchKey(song.Artist, song.Title)).ToHashSet();
        var (title, _) = DescribeForRecommendations(key);
        titles.Add(OnlineSongs.MatchKey(artist, title));
        // Un .mp3 que ya no está en el PC no se puede poner (se mira solo en las que van a salir).
        return [.. kept, .. first.Concat(ranked.Except(first)).Select(pick => pick.Song)
            .Where(song => titles.Add(OnlineSongs.MatchKey(song.Artist, song.Title)))
            .Where(song => song.IsOnline || File.Exists(song.Key)).Take(RecommendCount - kept.Count)];
    }

    private static HashSet<string> ArtistKeys(string artists)
    {
        var keys = artists.Split([',', '&', ';'], StringSplitOptions.RemoveEmptyEntries)
            .Select(OnlineSongs.Simplify).Where(name => name.Length > 0).ToHashSet();
        keys.Remove(OnlineSongs.Simplify(SongInfo.UnknownArtist));
        return keys;
    }

    private (string Title, string Artist) DescribeForRecommendations(string key) =>
        OnlineSongs.TryGet(key, out var track) ? (track.Title, track.Artists)
        : _library.TryGet(key, out var song) && song.Title.Length > 0 ? (song.Title, song.Artist)
        : _meta.TryGetValue(key, out var meta) ? (meta.Title, meta.Artist)
        : (SongInfo.FallbackTitle(key), "");

    /// <summary>El género que dijo Deezer al clasificarla, sin volver a preguntar.</summary>
    private long? KnownGenre(string key)
    {
        var (title, artist) = DescribeForRecommendations(key);
        // Las de una lista se clasificaron solo con su primer artista (ClassifyAsync).
        return _catalog.KnownGenre(OnlineSongs.IsOnline(key) ? artist.Split(',')[0].Trim() : artist, title);
    }

    private async Task LoadNewPicksAsync()
    {
        if (_newPicksLoading || _recommendFor is not { } key)
            return;
        int version = _recommendVersion;
        _newPicksLoading = true;
        _newPicksError = "";
        // Pasando canciones deprisa no se pregunta por cada una.
        await Task.Delay(RecommendDelay);
        if (version != _recommendVersion)
            return;
        IReadOnlyList<OnlineTrack>? picks = null;
        string error = "";
        try
        {
            // Las etiquetas de un .mp3 recién cargado puede que aún no se hayan leído.
            var (title, artist) = OnlineSongs.IsOnline(key) ? DescribeForRecommendations(key)
                : await Task.Run(() => SongInfo.Read(key, 0) is var info ? (info.Title, info.Artist) : default);
            bool isSong = OnlineSongs.TryGet(key, out var track) && track.CoverUrl is not null;
            // Solo el primer artista: con los invitados YouTube no siempre encuentra la canción.
            string mainArtist = artist == SongInfo.UnknownArtist ? "" : artist.Split(',')[0].Trim();
            var found = await YouTubeMusicLibrary.RecommendAsync(mainArtist, title, YouTubeMusicLibrary.VideoId(key), isSong);
            picks = PickNew(found, [OnlineSongs.MatchKey(artist, title)]);
        }
        catch (ListImportException ex)
        {
            error = ex.Message;
        }
        if (version != _recommendVersion)
            return;   // mientras tanto ha empezado otra canción
        _newPicksLoading = false;
        _newPicks = picks;
        _newPicksError = error;
        if (_recommendNew)
            ShowRecommendations();
    }

    /// <summary>Las seis primeras que ni se tienen, ni se han probado ya, ni están en <paramref name="except"/>.</summary>
    private List<OnlineTrack> PickNew(IReadOnlyList<OnlineTrack> found, IEnumerable<string> except)
    {
        var known = _library.Songs.Select(song => OnlineSongs.MatchKey(song.Artist, song.Title)).ToHashSet();
        known.UnionWith(_heardNewSongs);
        known.UnionWith(except);
        return found.Where(song => !_library.Contains(song.Key) && known.Add(MatchKey(song))).Take(RecommendCount).ToList();
    }

    private static string MatchKey(OnlineTrack track) => OnlineSongs.MatchKey(track.Artists, track.Title);

    // ───────────────────────────── AutoPlay ─────────────────────────────

    /// <summary>El interruptor está en las recomendadas y en el panel de una canción nueva: es el mismo ajuste.</summary>
    private void AutoPlay_Changed(object sender, RoutedEventArgs e)
    {
        bool on = ((ToggleButton)sender).IsChecked == true;
        if (on == _settings.AutoPlay)
            return;   // lo ha puesto ShowAutoPlay, no el usuario
        _settings.AutoPlay = on;
        _settings.Save();
        ShowAutoPlay();
    }

    private void ShowAutoPlay()
    {
        foreach (var toggle in new[] { AutoPlayToggle, NewSongAutoPlayToggle })
        {
            toggle.IsChecked = _settings.AutoPlay;
            toggle.ToolTip = _settings.AutoPlay
                ? "Activado: al terminar una canción suena sola la primera recomendada"
                : "Desactivado: al terminar la canción se para";
        }
    }

    /// <summary>
    /// Ha terminado una de tus canciones: suena la primera recomendada de la pestaña elegida. Si las nuevas
    /// no han llegado, o hay algo abierto que su panel taparía, una de las tuyas. false si no hay ninguna.
    /// </summary>
    private bool PlayRecommended()
    {
        bool busy = _isEditing || _listEditor?.IsEditing == true || !PlayerPanel.IsVisible ||
                    new UIElement[] { ListOverlay, DeleteOverlay, PickOverlay, YouTubeOverlay, NameOverlay }.Any(panel => panel.IsVisible);
        if (_recommendNew && !busy && NextNew(_newPicks) is { } track)
        {
            RewindSong();
            _newSongsFailed = 0;
            OpenNewSong(track, auto: true);
            _advanceAfterNewSong = true;
            return true;
        }
        return PlayNextOwn();
    }

    private OnlineTrack? NextNew(IReadOnlyList<OnlineTrack>? picks) =>
        picks?.FirstOrDefault(track => !_library.Contains(track.Key) && !_heardNewSongs.Contains(MatchKey(track)));

    private bool PlayNextOwn()
    {
        if (_ownPicks.FirstOrDefault(song => song.IsOnline || File.Exists(song.Key)) is not { } song)
            return PlayNextInList();
        PlaySaved(song.Key);   // sin cambiar de pestaña: puede que se esté mirando otra cosa
        return true;
    }

    /// <summary>Ha terminado la nueva del panel (o no se puede escuchar): sigue la primera de las otras.</summary>
    private async Task PlayNextNewSongAsync(PreviewBar bar)
    {
        await _morePicksTask;
        // Mientras llegaban se puede haber cerrado el panel, abierto otra o vuelto a poner esta.
        if (_settings.AutoPlay && _newSongBar == bar && !_previewPlaying && NextNew(_morePicks) is { } next)
            OpenNewSong(next, auto: true);
    }

    // ───────────────────────────── Enseñarlas ─────────────────────────────

    private void RecommendOwnTab_Click(object sender, RoutedEventArgs e) => ShowRecommendTab(false);

    private void RecommendNewTab_Click(object sender, RoutedEventArgs e) => ShowRecommendTab(true);

    private void ShowRecommendTab(bool fresh)
    {
        _recommendNew = fresh;
        if (fresh && _newPicks is null)
            _ = LoadNewPicksAsync();   // también para reintentarlo si no había conexión
        ShowRecommendations();
        RecommendScroll.ScrollToHorizontalOffset(0);
    }

    private void ShowRecommendations()
    {
        RecommendOwnTab.Tag = _recommendNew ? null : "Active";
        RecommendNewTab.Tag = _recommendNew ? "Active" : null;
        int version = ++_recommendCoverVersion;
        RecommendList.Children.Clear();
        if (_recommendNew)
        {
            foreach (var track in _newPicks ?? [])
                RecommendList.Children.Add(CreateNewCard(track));
        }
        else
        {
            foreach (var song in _ownPicks)
            {
                string title = song.Title.Length > 0 ? song.Title : SongInfo.FallbackTitle(song.Key);
                var card = CreateRecommendCard(title, song.Artist, out var cover);
                card.ToolTip = $"Ir a «{title}» y escucharla";
                card.Click += (_, _) => PickOwnRecommendation(song.Key);
                RecommendList.Children.Add(card);
                _ = LoadRecommendCoverAsync(song, cover, version);
            }
        }
        RecommendStatus.Text = RecommendList.Children.Count > 0 ? ""
            : !_recommendNew ? "Guarda más canciones y aquí saldrán las que mejor van con la que suena."
            : _newPicksLoading ? "Buscando canciones nuevas…"
            : _newPicksError.Length > 0 ? _newPicksError
            : "No hay canciones nuevas parecidas a esta.";
    }

    private Button CreateNewCard(OnlineTrack track)
    {
        var card = CreateRecommendCard(track.Title, track.Artists, out var cover);
        if (LoadImage(YouTubeMusicLibrary.ThumbnailUrl(track), cover.Height) is { } image)
            SetTrendingCover(cover, image);
        card.ToolTip = $"Escuchar «{track.Title}» sin guardarla";
        card.Click += (_, _) => OpenNewSong(track);
        return card;
    }

    private Button CreateRecommendCard(string title, string artist, out Border cover)
    {
        cover = CreatePickCover();
        var texts = CreateYouTubeTexts(title, artist);
        texts.Margin = new Thickness(10, 0, 0, 0);
        Grid.SetColumn(texts, 1);
        var content = new Grid();
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        content.Children.Add(cover);
        content.Children.Add(texts);
        var card = new Button
        {
            Style = (Style)FindResource("SongRowButton"),
            Width = 210,
            Padding = new Thickness(5),
            Margin = new Thickness(0, 0, 8, 0),
            VerticalAlignment = VerticalAlignment.Top,
            Content = content,
        };
        AutomationProperties.SetName(card, $"Recomendada: {title}");
        return card;
    }

    private async Task LoadRecommendCoverAsync(SavedSong song, Border cover, int version)
    {
        try
        {
            // Una guardada que no está cargada aún no se conoce: sin esto no se encuentra su portada.
            if (song.IsOnline && !OnlineSongs.TryGet(song.Key, out _))
                OnlineSongs.Register(song.ToTrack());
            var image = await Task.Run(() => SongInfo.Read(song.Key, YouTubeThumbSize * 2).Cover);
            if (image is not null && version == _recommendCoverVersion)
                SetTrendingCover(cover, image);
        }
        catch (Exception)
        {
            // Sin portada: se queda el icono.
        }
    }

    /// <summary>Imagen de Internet, que WPF descarga en segundo plano; null si la dirección no vale.</summary>
    private static BitmapImage? LoadImage(string url, double height)
    {
        try
        {
            var image = new BitmapImage();
            image.BeginInit();
            image.UriSource = new Uri(url);
            image.DecodePixelHeight = (int)height * 2;
            image.EndInit();
            return image;
        }
        catch (Exception ex) when (ex is UriFormatException or NotSupportedException)
        {
            return null;
        }
    }

    private void RecommendScroll_PreviewMouseWheel(object sender, MouseWheelEventArgs e)
    {
        var scroll = (ScrollViewer)sender;
        scroll.ScrollToHorizontalOffset(scroll.HorizontalOffset - e.Delta);
        e.Handled = true;
    }

    /// <summary>El panel va justo encima de los controles: en la vista original, dentro de ella; si no, sobre la barra de abajo.</summary>
    private void MoveRecommendations()
    {
        var target = SingleViewVisible ? SingleRecommendHost : BarRecommendHost;
        BarRecommendHost.Visibility = target == BarRecommendHost ? Visibility.Visible : Visibility.Collapsed;
        if (RecommendPanel.Parent == target)
            return;
        if (RecommendPanel.Parent is Decorator current)
            current.Child = null;
        target.Child = RecommendPanel;
    }

    /// <summary>Una tuya: el programa va a ella en tu colección (la pestaña Canciones) y la pone.</summary>
    private void PickOwnRecommendation(string key)
    {
        if (_section != Section.Songs)
            SetSection(Section.Songs);
        PickSearchResult(key);
    }

    // ─────────────────────── Panel de una canción nueva ───────────────────────

    private void OpenNewSong(OnlineTrack track, bool auto = false)
    {
        StopPreview();   // si se estaba probando una del momento; la música sigue en pausa
        var bar = new PreviewBar(track, NewSongPlay, NewSongSeek, NewSongTime, NewSongTotal);
        // Al pasar a otra dentro del panel se sigue viendo lo mismo: la portada o el vídeo.
        bool open = _newSongBar is not null;
        _newSongBar = bar;
        _newSongAuto = auto;
        _newSongOriginal &= open;
        _newSongClipSought = false;
        _heardNewSongs.Add(MatchKey(track));
        ResetPreviewBar(bar);
        NewSongTitle.Text = track.Title;
        NewSongArtist.Text = track.Artists;
        NewSongStatus.Text = "";
        NewSongCover.Background = null;
        _ = LoadNewSongCoverAsync(bar);
        NewSongSaveHost.Child = CreateSaveButton(track);
        NewSongOverlay.Visibility = Visibility.Visible;
        NewSongOverlay.Focus();   // para que Esc lo cierre
        _ = StartPreviewAsync(bar);
        if (_newSongOriginal)
            _ = LoadNewSongClipAsync(bar);
        _morePicksTask = LoadMorePicksAsync(bar);
    }

    /// <summary>Otras nuevas para el panel: de la radio de la que se está probando, y distintas de las de fuera.</summary>
    private async Task LoadMorePicksAsync(PreviewBar bar)
    {
        var track = bar.Track;
        _morePicks = null;
        ShowMorePicks("Buscando más canciones…");
        string status = "No hay más canciones nuevas parecidas a esta.";
        IReadOnlyList<OnlineTrack> picks = [];
        try
        {
            var found = await YouTubeMusicLibrary.RecommendAsync(track.MainArtist, track.Title,
                YouTubeMusicLibrary.VideoId(track.Key), track.CoverUrl is not null);
            picks = PickNew(found, (_newPicks ?? []).Select(MatchKey));
        }
        catch (ListImportException ex)
        {
            status = ex.Message;
        }
        if (_newSongBar != bar)
            return;   // mientras tanto se ha cerrado o se ha abierto otra
        _morePicks = picks;
        ShowMorePicks(status);
    }

    private void ShowMorePicks(string emptyStatus)
    {
        NewSongMoreList.Children.Clear();
        foreach (var track in _morePicks ?? [])
            NewSongMoreList.Children.Add(CreateNewCard(track));
        NewSongMoreStatus.Text = NewSongMoreList.Children.Count > 0 ? "" : emptyStatus;
        NewSongMoreScroll.ScrollToHorizontalOffset(0);
    }

    private async Task LoadNewSongCoverAsync(PreviewBar bar)
    {
        var image = await Task.Run(() => SongInfo.ReadCover(bar.Track, CoverDecodeSize));
        if (image is not null && _newSongBar == bar)
            NewSongCover.Background = new ImageBrush(image) { Stretch = Stretch.UniformToFill };
    }

    private void NewSongPlay_Click(object sender, RoutedEventArgs e)
    {
        if (_newSongBar is not { } bar)
            return;
        NewSongStatus.Text = "";
        TogglePreview(bar);
    }

    private void NewSongSeek_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (!_previewUpdating && _newSongBar is { } bar && _preview == bar)
            _previewVideo?.Seek(e.NewValue);
    }

    private void NewSongView_Click(object sender, RoutedEventArgs e)
    {
        _newSongOriginal = !_newSongOriginal;
        ShowNewSongPicture();
        if (_newSongOriginal && !_newSongClipSought && _newSongBar is { } bar)
            _ = LoadNewSongClipAsync(bar);
    }

    /// <summary>Cambia la imagen fija que trae la canción por su videoclip, si lo tiene, por donde iba.</summary>
    private async Task LoadNewSongClipAsync(PreviewBar bar)
    {
        _newSongClipSought = true;
        if (await YouTubeMusicLibrary.FindClipAsync(bar.Track) is not { } clip)
            return;
        if (_newSongBar != bar)
            return;   // mientras se buscaba se ha cerrado o se ha abierto otra
        if (_preview != bar || _previewVideo is not { } video)
        {
            _newSongClipSought = false;   // no estaba sonando: se busca otra vez si se vuelve a pedir
            return;
        }
        _previewVideoReady = false;
        ShowNewSongPicture();   // la portada hasta que el videoclip tenga imagen
        video.Load([clip, bar.Track.Id], bar.Slider.Value);
    }

    /// <summary>
    /// En el panel, la portada (marco cuadrado) o el vídeo (16:9). Hasta que el vídeo tiene imagen se
    /// sigue viendo la portada, como en la vista original del reproductor.
    /// </summary>
    private void ShowNewSongPicture()
    {
        if (_newSongBar is null)
            return;
        NewSongViewButton.Content = _newSongOriginal ? "Ver portada" : "Vista original";
        NewSongViewButton.ToolTip = _newSongOriginal ? "Volver a la portada del álbum" : "Ver su vídeo de YouTube";
        MovePreviewVideo();
        bool video = _newSongOriginal && _previewVideoReady;
        NewSongVideoHost.Opacity = video ? 1 : 0;
        NewSongFrame.Width = video ? 560 : 400;
        NewSongFrame.Height = video ? 315 : 400;
    }

    /// <summary>Pone el vídeo de la prueba en su hueco (a la vista o solo para oírlo) sin volver a cargarlo.</summary>
    private void MovePreviewVideo()
    {
        Decorator host = _newSongBar is not null && _newSongOriginal ? NewSongVideoHost : PreviewVideoHost;
        if (_previewVideo is not { } video || _previewVideoHost == host)
            return;
        if (_previewVideoHost is { } old)
            old.Child = null;
        _previewVideoHost = host;
        host.Child = video.View;
    }

    private void NewSongVideoHost_SizeChanged(object sender, SizeChangedEventArgs e) =>
        NewSongVideoHost.Clip = new RectangleGeometry(new Rect(e.NewSize), 16, 16);

    private void NewSongOverlay_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Escape)
            return;
        CloseNewSong();
        e.Handled = true;
    }

    private void NewSongClose_Click(object sender, RoutedEventArgs e) => CloseNewSong();

    /// <summary>
    /// Cierra el panel, y la música que sonaba sigue por donde iba. Si lo abrió AutoPlay porque ya había
    /// terminado, suena la siguiente de las tuyas.
    /// </summary>
    private void CloseNewSong()
    {
        NewSongOverlay.Visibility = Visibility.Collapsed;
        NewSongCover.Background = null;
        NewSongVideoHost.Opacity = 0;
        _newSongBar = null;
        _morePicks = null;
        NewSongMoreList.Children.Clear();
        bool advance = _advanceAfterNewSong && _settings.AutoPlay;
        _advanceAfterNewSong = false;
        ClosePreview();
        if (advance && !_isPlaying)
            PlayNextOwn();
    }
}
