using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Launcherito;

/// <summary>
/// Buscar canciones en YouTube y quedárselas: la barra de la pantalla inicial, «＋ Desde YouTube»
/// arriba y la última fila del buscador abren un panel con canciones, vídeos, álbumes y artistas, o
/// leen el enlace de un vídeo. Un álbum o un artista se abre para ver sus canciones. Cada canción se
/// puede escuchar sin guardarla (MainWindow.Preview.cs); las que se guardan van a «Tus canciones»
/// como las de YouTube Music y suenan con su vídeo.
/// </summary>
public partial class MainWindow
{
    private const int YouTubeThumbSize = 56;
    private static readonly Brush YouTubeThumbFill = Frozen(new SolidColorBrush(Color.FromRgb(0x22, 0x22, 0x22)));
    private static readonly Brush YouTubeSavedFill = Frozen(new SolidColorBrush(Color.FromRgb(0x2A, 0x2A, 0x2A)));

    /// <summary>Lo que se ve en el panel: una búsqueda, o las canciones de un álbum o de un artista.</summary>
    private sealed record YouTubePage(string Title, YouTubeFound Found, string Status, bool IsArtist = false)
    {
        public bool ShowAlbums { get; set; }      // en un artista: sus álbumes (si no, sus canciones)
        public double Scroll { get; set; }        // por dónde iba, para volver al mismo sitio
    }

    private YouTubeSearchKind _youTubeKind;   // la pestaña elegida
    // La búsqueda y, encima, los álbumes y artistas que se van abriendo; «Volver» quita el último.
    private readonly Stack<YouTubePage> _youTubePages = new();
    // Lo ya buscado con el mismo texto en cada pestaña: al volver a una no se espera otra vez.
    private readonly Dictionary<YouTubeSearchKind, YouTubePage> _youTubeFound = new();
    private string _youTubeFoundText = "";
    private int _youTubeSearchVersion;  // descarta resultados de una búsqueda anterior que llegan tarde

    // ─────────────────────────── Abrir el panel ───────────────────────────

    private void YouTubeSearchButton_Click(object sender, RoutedEventArgs e) => OpenYouTubeSearch(null);

    private void StartYouTubeBox_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Enter)
            return;
        string query = StartYouTubeBox.Text.Trim();
        StartYouTubeBox.Text = "";
        OpenYouTubeSearch(query);
    }

    /// <summary>Fila final del buscador de canciones: «Buscar «…» en YouTube».</summary>
    private Button CreateYouTubeSearchRow(string query)
    {
        var content = new StackPanel { Orientation = Orientation.Horizontal };
        content.Children.Add(new TextBlock
        {
            Text = "",   // vídeo
            FontFamily = IconFont,
            Foreground = (Brush)FindResource("YouTubeMusicRed"),
            VerticalAlignment = VerticalAlignment.Center,
            Width = 32,
        });
        var text = new TextBlock { VerticalAlignment = VerticalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis };
        text.Inlines.Add("Buscar «");
        text.Inlines.Add(new System.Windows.Documents.Run(query) { FontWeight = FontWeights.SemiBold });
        text.Inlines.Add("» en YouTube");
        content.Children.Add(text);

        var row = new Button { Style = (Style)FindResource("SongRowButton"), Content = content };
        row.Click += (_, _) =>
        {
            SearchBox.Text = "";   // cierra la lista
            Keyboard.ClearFocus();
            OpenYouTubeSearch(query);
        };
        return row;
    }

    /// <summary>Abre el panel; con texto, busca (o lee el enlace) al momento.</summary>
    private void OpenYouTubeSearch(string? query)
    {
        SearchPopup.IsOpen = false;
        ClosePreview();   // si se estaba probando una del momento
        YouTubeOverlay.Visibility = Visibility.Visible;
        MoveYouTubeHelp(true);
        if (!string.IsNullOrWhiteSpace(query))
        {
            YouTubeQueryBox.Text = query.Trim();
            _ = RunYouTubeSearchAsync();
        }
        else if (YouTubeResults.Children.Count == 0)
        {
            ShowYouTubeStatus("");
        }
        Dispatcher.BeginInvoke(() =>
        {
            YouTubeQueryBox.Focus();
            YouTubeQueryBox.SelectAll();
        }, DispatcherPriority.Input);
    }

    /// <summary>La explicación avanza hacia la derecha sin parar mientras el panel está abierto.</summary>
    private void MoveYouTubeHelp(bool move)
    {
        if (!move)
        {
            YouTubeHelpShift.BeginAnimation(TranslateTransform.XProperty, null);
            return;
        }
        YouTubeHelpTexts.Measure(new Size(double.PositiveInfinity, double.PositiveInfinity));
        double copy = YouTubeHelpTexts.DesiredSize.Width / 2;   // un texto y su hueco
        // Al llegar a 0 la primera copia está justo donde empezó la segunda: el salto no se nota.
        YouTubeHelpShift.BeginAnimation(TranslateTransform.XProperty,
            new DoubleAnimation(-copy, 0, TimeSpan.FromSeconds(copy / YouTubeHelpSpeed)) { RepeatBehavior = RepeatBehavior.Forever });
    }

    private const double YouTubeHelpSpeed = 40;   // píxeles por segundo

    private void YouTubeOverlay_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Escape)
            return;
        if (_youTubePages.Count > 1)
            GoBackInYouTube();
        else
            CloseYouTubeSearch();
        e.Handled = true;
    }

    private void YouTubeClose_Click(object sender, RoutedEventArgs e) => CloseYouTubeSearch();

    /// <summary>Se cierra; la búsqueda se queda para cuando se vuelva a abrir.</summary>
    private void CloseYouTubeSearch()
    {
        _youTubeSearchVersion++;   // si aún se estaba buscando, se descarta
        YouTubeSearchGo.IsEnabled = true;
        ClosePreview();
        MoveYouTubeHelp(false);
        YouTubeOverlay.Visibility = Visibility.Collapsed;
    }

    // ─────────────────────────────── Buscar ───────────────────────────────

    private void YouTubeQueryBox_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter)
            _ = RunYouTubeSearchAsync();
    }

    private void YouTubeSearchGo_Click(object sender, RoutedEventArgs e) => _ = RunYouTubeSearchAsync();

    private void YouTubeSongsTab_Click(object sender, RoutedEventArgs e) => SetYouTubeTab(YouTubeSearchKind.Songs);

    private void YouTubeVideosTab_Click(object sender, RoutedEventArgs e) => SetYouTubeTab(YouTubeSearchKind.Videos);

    private void YouTubeAlbumsTab_Click(object sender, RoutedEventArgs e) => SetYouTubeTab(YouTubeSearchKind.Albums);

    private void YouTubeArtistsTab_Click(object sender, RoutedEventArgs e) => SetYouTubeTab(YouTubeSearchKind.Artists);

    /// <summary>Cambia de pestaña y repite la búsqueda escrita (o enseña la de antes, si es la misma).</summary>
    private void SetYouTubeTab(YouTubeSearchKind kind)
    {
        if (_youTubeKind == kind)
            return;
        _youTubeKind = kind;
        YouTubeSongsTab.Tag = kind == YouTubeSearchKind.Songs ? "Active" : null;
        YouTubeVideosTab.Tag = kind == YouTubeSearchKind.Videos ? "Active" : null;
        YouTubeAlbumsTab.Tag = kind == YouTubeSearchKind.Albums ? "Active" : null;
        YouTubeArtistsTab.Tag = kind == YouTubeSearchKind.Artists ? "Active" : null;

        string text = YouTubeQueryBox.Text.Trim();
        if (text.Length == 0 || YouTubeMusicLibrary.VideoIdFromLink(text) is not null)
            return;
        if (text == _youTubeFoundText && _youTubeFound.TryGetValue(kind, out var known))
        {
            _youTubeSearchVersion++;
            YouTubeSearchGo.IsEnabled = true;
            ShowYouTubeSearch(known);
        }
        else
        {
            _ = RunYouTubeSearchAsync();
        }
    }

    /// <summary>
    /// Lo escrito puede ser el enlace de un vídeo (se lee ese vídeo), el de una lista o un álbum (se
    /// abre el panel de listas) o el texto que se busca.
    /// </summary>
    private async Task RunYouTubeSearchAsync()
    {
        string text = YouTubeQueryBox.Text.Trim();
        if (text.Length == 0)
            return;
        int version = ++_youTubeSearchVersion;
        var kind = _youTubeKind;

        string? videoId = YouTubeMusicLibrary.VideoIdFromLink(text);
        if (videoId is null && OnlineSongs.ParseLink(text) is not null)
        {
            // Enlace de una lista entera: la añade el panel de siempre.
            CloseYouTubeSearch();
            OpenListDialog(OnlineSongs.ParseLink(text)!.Source);
            ListLinkBox.Text = text;
            _ = AddListAsync();
            return;
        }

        YouTubeSearchGo.IsEnabled = false;
        ShowYouTubeStatus(videoId is not null ? "Leyendo el vídeo…" : $"Buscando «{text}» en YouTube…");
        YouTubePage page;
        try
        {
            if (videoId is not null)
            {
                var track = await YouTubeMusicLibrary.LoadVideoAsync(videoId);
                page = new YouTubePage("", new YouTubeFound([track], [], null), "Vídeo del enlace:");
            }
            else
            {
                var found = await YouTubeMusicLibrary.SearchAsync(text, kind);
                page = new YouTubePage("", found,
                    found.Count == 0 ? $"YouTube no ha encontrado nada para «{text}»."
                    : found.Corrected is { } corrected ? $"No hay nada para «{text}». Lo más parecido: «{corrected}»"
                    : "");
            }
        }
        catch (ListImportException ex)
        {
            if (version == _youTubeSearchVersion)
            {
                YouTubeSearchGo.IsEnabled = true;
                ShowYouTubeStatus(ex.Message, error: true);
            }
            return;
        }
        if (version != _youTubeSearchVersion)
            return;   // mientras tanto se ha buscado otra cosa o se ha cerrado el panel

        YouTubeSearchGo.IsEnabled = true;
        if (videoId is null)
        {
            if (text != _youTubeFoundText)
                _youTubeFound.Clear();
            _youTubeFoundText = text;
            _youTubeFound[kind] = page;
        }
        ShowYouTubeSearch(page);
    }

    /// <summary>Enseña una búsqueda, cerrando los álbumes y artistas que estuvieran abiertos.</summary>
    private void ShowYouTubeSearch(YouTubePage page)
    {
        _youTubePages.Clear();
        page.Scroll = 0;
        _youTubePages.Push(page);
        ShowYouTubePage();
    }

    private void ShowYouTubeStatus(string text, bool error = false)
    {
        YouTubeStatus.Foreground = (Brush)FindResource(error ? "DangerRed" : "Muted");
        YouTubeStatus.Text = text;
        YouTubeStatus.Visibility = text.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    // ───────────────────────── Álbumes y artistas ─────────────────────────

    /// <summary>Abre un álbum o un artista de los resultados: sus canciones (y los álbumes del artista).</summary>
    private async Task OpenYouTubeCollectionAsync(YouTubeCollection item)
    {
        int version = ++_youTubeSearchVersion;
        YouTubeSearchGo.IsEnabled = true;
        ShowYouTubeStatus($"Abriendo «{item.Title}»…");
        YouTubePage page;
        try
        {
            var found = item.IsArtist
                ? await YouTubeMusicLibrary.LoadArtistAsync(item.Id)
                : new YouTubeFound((await YouTubeMusicLibrary.LoadAsync("album", item.Id)).Tracks, [], null);
            page = new YouTubePage(item.Title, found, item.IsArtist ? "" : item.Detail, item.IsArtist)
            {
                ShowAlbums = found.Tracks.Count == 0,
            };
        }
        catch (ListImportException ex)
        {
            if (version == _youTubeSearchVersion)
                ShowYouTubeStatus(ex.Message, error: true);
            return;
        }
        if (version != _youTubeSearchVersion)
            return;
        if (_youTubePages.TryPeek(out var from))
            from.Scroll = YouTubeScroll.VerticalOffset;
        _youTubePages.Push(page);
        ShowYouTubePage();
    }

    private void YouTubeBack_Click(object sender, RoutedEventArgs e) => GoBackInYouTube();

    private void GoBackInYouTube()
    {
        if (_youTubePages.Count < 2)
            return;
        _youTubeSearchVersion++;   // si se estaba abriendo otro, se descarta
        YouTubeSearchGo.IsEnabled = true;
        _youTubePages.Pop();
        ShowYouTubePage();
    }

    private void YouTubeArtistSongsTab_Click(object sender, RoutedEventArgs e) => ShowArtistAlbums(false);

    private void YouTubeArtistAlbumsTab_Click(object sender, RoutedEventArgs e) => ShowArtistAlbums(true);

    private void ShowArtistAlbums(bool albums)
    {
        if (!_youTubePages.TryPeek(out var page) || page.ShowAlbums == albums)
            return;
        page.ShowAlbums = albums;
        page.Scroll = 0;
        ShowYouTubePage();
    }

    /// <summary>Dibuja lo último abierto: la búsqueda, un álbum o un artista.</summary>
    private void ShowYouTubePage()
    {
        StopPreview();   // la fila de la canción que se probaba desaparece
        var page = _youTubePages.Peek();
        bool inside = _youTubePages.Count > 1;
        YouTubeTabs.Visibility = inside ? Visibility.Collapsed : Visibility.Visible;
        YouTubePageBar.Visibility = inside ? Visibility.Visible : Visibility.Collapsed;
        YouTubePageTitle.Text = page.Title;
        YouTubeArtistTabs.Visibility = page.IsArtist ? Visibility.Visible : Visibility.Collapsed;
        YouTubeArtistSongsTab.Content = $"Canciones ({page.Found.Tracks.Count})";
        YouTubeArtistAlbumsTab.Content = $"Álbumes ({page.Found.Collections.Count})";
        YouTubeArtistSongsTab.Tag = page.ShowAlbums ? null : "Active";
        YouTubeArtistAlbumsTab.Tag = page.ShowAlbums ? "Active" : null;
        ShowYouTubeStatus(page.Status);

        YouTubeResults.Children.Clear();
        // En una búsqueda solo hay una de las dos cosas; en un artista se elige con sus pestañas.
        if (!page.IsArtist || !page.ShowAlbums)
        {
            foreach (var track in page.Found.Tracks)
                YouTubeResults.Children.Add(CreateYouTubeRow(track));
        }
        if (!page.IsArtist || page.ShowAlbums)
        {
            foreach (var item in page.Found.Collections)
                YouTubeResults.Children.Add(CreateYouTubeCollectionRow(item));
        }
        YouTubeScroll.UpdateLayout();
        YouTubeScroll.ScrollToVerticalOffset(page.Scroll);
        if (!YouTubeQueryBox.IsKeyboardFocused)
            YouTubeOverlay.Focus();   // la fila pulsada ya no está: sin esto Esc dejaría de funcionar
    }

    // ───────────────────────────── Resultados ─────────────────────────────

    /// <summary>Imagen de una fila; redonda en los artistas.</summary>
    private static Border CreateYouTubeThumb(string? url, bool round)
    {
        var thumb = new Border
        {
            Width = YouTubeThumbSize,
            Height = YouTubeThumbSize,
            CornerRadius = new CornerRadius(round ? YouTubeThumbSize / 2 : 6),
            Background = YouTubeThumbFill,
            Margin = new Thickness(4, 4, 0, 4),
        };
        if (url is null)
            return thumb;
        try
        {
            // WPF la descarga en segundo plano; mientras tanto se ve el fondo gris.
            var image = new BitmapImage();
            image.BeginInit();
            image.UriSource = new Uri(url);
            image.DecodePixelHeight = YouTubeThumbSize * 2;
            image.EndInit();
            thumb.Background = new ImageBrush(image) { Stretch = Stretch.UniformToFill };
        }
        catch (Exception ex) when (ex is UriFormatException or NotSupportedException)
        {
            // Sin imagen: se queda el fondo.
        }
        return thumb;
    }

    private StackPanel CreateYouTubeTexts(string title, string detail)
    {
        var texts = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(14, 0, 12, 0) };
        texts.Children.Add(new TextBlock
        {
            Text = title,
            FontSize = 14,
            FontWeight = FontWeights.SemiBold,
            TextTrimming = TextTrimming.CharacterEllipsis,
            ToolTip = title,
        });
        texts.Children.Add(new TextBlock
        {
            Text = detail,
            FontSize = 12,
            Foreground = (Brush)FindResource("Muted"),
            TextTrimming = TextTrimming.CharacterEllipsis,
            Margin = new Thickness(0, 2, 0, 0),
        });
        return texts;
    }

    /// <summary>Fila de una canción: imagen, título y artista, el pequeño reproductor para probarla y «Guardar».</summary>
    private Grid CreateYouTubeRow(OnlineTrack track)
    {
        var row = new Grid { Margin = new Thickness(0, 0, 0, 4) };
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var texts = CreateYouTubeTexts(track.Title, track.Artists);
        var preview = CreatePreviewBar(track);
        var save = CreateSaveButton(track, () => ShowYouTubeStatus($"«{track.Title}» se ha guardado en «Tus canciones»"));

        Grid.SetColumn(texts, 1);
        Grid.SetColumn(preview, 2);
        Grid.SetColumn(save, 3);
        row.Children.Add(CreateYouTubeThumb(YouTubeMusicLibrary.ThumbnailUrl(track), round: false));
        row.Children.Add(texts);
        row.Children.Add(preview);
        row.Children.Add(save);
        return row;
    }

    /// <summary>«Guardar», al lado del pequeño reproductor (en el buscador y en las playlists del momento).</summary>
    private Button CreateSaveButton(OnlineTrack track, Action? saved = null)
    {
        var save = new Button
        {
            Style = (Style)FindResource("ColorPillButton"),
            FontSize = 13,
            FontWeight = FontWeights.SemiBold,
            Padding = new Thickness(12, 7, 12, 7),
            Margin = new Thickness(10, 0, 4, 0),
            Width = 104,
            VerticalAlignment = VerticalAlignment.Center,
        };
        UpdateYouTubeSaveButton(save, track);
        save.Click += (_, _) =>
        {
            SaveTrack(track);
            UpdateYouTubeSaveButton(save, track);
            saved?.Invoke();
        };
        return save;
    }

    /// <summary>Fila de un álbum o de un artista: al pulsarla se ven sus canciones.</summary>
    private Button CreateYouTubeCollectionRow(YouTubeCollection item)
    {
        var content = new Grid();
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        content.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var texts = CreateYouTubeTexts(item.Title, item.Detail);
        var arrow = new TextBlock
        {
            Text = "\uE76C",   // flecha a la derecha
            FontFamily = IconFont,
            FontSize = 13,
            Foreground = (Brush)FindResource("Muted"),
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(0, 0, 8, 0),
        };
        Grid.SetColumn(texts, 1);
        Grid.SetColumn(arrow, 2);
        content.Children.Add(CreateYouTubeThumb(item.ImageUrl, round: item.IsArtist));
        content.Children.Add(texts);
        content.Children.Add(arrow);

        var row = new Button
        {
            Style = (Style)FindResource("SongRowButton"),
            Padding = new Thickness(0),
            Margin = new Thickness(0, 0, 0, 4),
            Content = content,
        };
        AutomationProperties.SetName(row, item.Title);
        row.Click += (_, _) => _ = OpenYouTubeCollectionAsync(item);
        return row;
    }

    /// <summary>«Guardar» en rojo, o apagado si ya está en «Tus canciones» o se tiene en .mp3.</summary>
    private void UpdateYouTubeSaveButton(Button save, OnlineTrack track)
    {
        string? mp3 = OwnedMp3(track);
        bool saved = _library.Contains(track.Key);
        save.IsEnabled = mp3 is null && !saved;
        save.Content = new TextBlock
        {
            Text = mp3 is not null ? "Ya en .mp3" : saved ? "✓  Guardada" : "Guardar",
            TextAlignment = TextAlignment.Center,
        };
        save.Background = save.IsEnabled ? (Brush)FindResource("YouTubeMusicRed") : YouTubeSavedFill;
        save.Foreground = save.IsEnabled ? Brushes.White : (Brush)FindResource("Muted");
        save.ToolTip = save.IsEnabled ? "Guardarla en «Tus canciones» y en el mosaico" : null;
        AutomationProperties.SetName(save, save.IsEnabled ? $"Guardar {track.Title}" : $"{track.Title} ya está guardada");
    }

    /// <summary>El .mp3 cargado que es esta misma canción, si lo hay (entonces no hace falta guardarla).</summary>
    private string? OwnedMp3(OnlineTrack track) =>
        _localSongs.TryGetValue(OnlineSongs.MatchKey(track.Artists, track.Title), out var path) ? path : null;

    /// <summary>Guarda la canción en «Tus canciones» y la pone en el mosaico, sin ponerla a sonar.</summary>
    private void SaveTrack(OnlineTrack track)
    {
        string key = track.Key;
        OnlineSongs.Register(track);
        _library.Add([SavedSong.FromTrack(track)]);
        // Con el mosaico vacío no se carga: empezaría a sonar sola. Queda en «Tus canciones».
        if (_playlist.Count > 0 && !_tiles.ContainsKey(key))
            AddToPlaylist([key]);
        UpdateLibraryButtons();

        ShowListStatus($"«{track.Title}» se ha guardado en «Tus canciones»", track.Source);
    }
}
