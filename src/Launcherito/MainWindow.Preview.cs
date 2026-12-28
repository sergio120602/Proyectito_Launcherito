using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Microsoft.Web.WebView2.Core;

namespace Launcherito;

/// <summary>
/// El pequeño reproductor que lleva cada canción en el buscador de YouTube y en las playlists del
/// momento: para escucharla antes de decidir si se guarda. Usa su propio vídeo oculto, no toca la lista
/// de reproducción ni «Tus canciones», y mientras tanto la música que sonaba se queda en pausa (vuelve
/// al cerrar el panel o la playlist).
/// </summary>
public partial class MainWindow
{
    private static readonly Brush PreviewFill = Frozen(new SolidColorBrush(Color.FromRgb(0x0B, 0x0B, 0x0B)));

    /// <summary>Los controles de una fila, o los del panel de una canción nueva (que enseña aparte lo que dura: Total).</summary>
    private sealed record PreviewBar(OnlineTrack Track, Button Button, Slider Slider, TextBlock Time, TextBlock? Total = null);

    private PreviewBar? _preview;          // la fila que se está probando
    private bool _previewPlaying;
    private bool _previewUpdating;         // la barra la mueve el vídeo, no el usuario
    private bool _previewAlternatives;     // ya se han buscado otros vídeos de la canción
    private bool _resumeAfterPreview;      // sonaba música antes de probar
    private YouTubeVideo? _previewVideo;   // se reutiliza de una fila a otra; se libera al cerrar
    private Decorator? _previewVideoHost;  // PreviewVideoHost (solo se oye) o NewSongVideoHost (a la vista)
    private bool _previewVideoReady;       // ya se ve la imagen del vídeo

    /// <summary>▶, barra y tiempo, en una píldora.</summary>
    private Border CreatePreviewBar(OnlineTrack track)
    {
        var button = new Button
        {
            Style = (Style)FindResource("IconButton"),
            Width = 34,
            Height = 34,
            FontSize = 13,
        };
        var slider = new Slider
        {
            Style = (Style)FindResource("SeekBar"),
            Width = 110,
            Margin = new Thickness(4, 0, 0, 0),
            VerticalAlignment = VerticalAlignment.Center,
        };
        var time = new TextBlock
        {
            Width = 44,
            FontSize = 12,
            Foreground = (Brush)FindResource("Muted"),
            TextAlignment = TextAlignment.Center,
            VerticalAlignment = VerticalAlignment.Center,
            Margin = new Thickness(4, 0, 8, 0),
        };
        var content = new StackPanel { Orientation = Orientation.Horizontal };
        content.Children.Add(button);
        content.Children.Add(slider);
        content.Children.Add(time);

        var bar = new PreviewBar(track, button, slider, time);
        ResetPreviewBar(bar);
        // Si la lista se ha redibujado mientras se probaba esta canción, sigue en su fila nueva.
        if (IsPreviewing(track) && _newSongBar is null)
        {
            var previous = _preview!;
            _preview = bar;
            ActivatePreviewBar(bar);
            SetPreviewTime(bar, previous.Slider.Value, previous.Slider.Maximum);
            bar.Time.Text = previous.Time.Text;
        }
        button.Click += (_, _) => TogglePreview(bar);
        slider.ValueChanged += (_, e) =>
        {
            if (!_previewUpdating && _preview == bar)
                _previewVideo?.Seek(e.NewValue);
        };
        return new Border
        {
            Background = PreviewFill,
            CornerRadius = new CornerRadius(17),
            VerticalAlignment = VerticalAlignment.Center,
            Child = content,
        };
    }

    /// <summary>Deja la fila como al principio: ▶, la barra a cero y lo que dura la canción.</summary>
    private void ResetPreviewBar(PreviewBar bar)
    {
        SetPreviewIcon(bar, playing: false);
        SetPreviewTime(bar, 0, Math.Max(1, bar.Track.Duration.TotalSeconds));
        bar.Slider.IsEnabled = false;
        bar.Slider.Opacity = 0.5;
        string total = bar.Track.Duration > TimeSpan.Zero ? Format(bar.Track.Duration) : "";
        if (bar.Total is null)
        {
            bar.Time.Text = total;
        }
        else
        {
            bar.Time.Text = "0:00";
            bar.Total.Text = total;
        }
    }

    private bool IsPreviewing(OnlineTrack track) => _preview?.Track.Key == track.Key;

    private void ActivatePreviewBar(PreviewBar bar)
    {
        SetPreviewIcon(bar, _previewPlaying);
        bar.Slider.IsEnabled = true;
        bar.Slider.Opacity = 1;
    }

    private static void SetPreviewIcon(PreviewBar bar, bool playing)
    {
        bar.Button.Content = playing ? PauseIcon : PlayIcon;
        bar.Button.ToolTip = playing ? "Pausa" : "Escucharla sin guardarla";
        AutomationProperties.SetName(bar.Button, $"{(playing ? "Pausar" : "Escuchar")} {bar.Track.Title}");
    }

    private void SetPreviewTime(PreviewBar bar, double time, double duration)
    {
        _previewUpdating = true;
        bar.Slider.Maximum = duration;
        bar.Slider.Value = time;
        _previewUpdating = false;
    }

    private void TogglePreview(PreviewBar bar)
    {
        if (_preview != bar)
        {
            _ = StartPreviewAsync(bar);
            return;
        }
        _previewPlaying = !_previewPlaying;
        if (_previewPlaying)
        {
            PauseForPreview();
            _previewVideo?.Play();
        }
        else
        {
            _previewVideo?.Pause();
        }
        SetPreviewIcon(bar, _previewPlaying);
    }

    /// <summary>No suenan dos cosas a la vez: la música se pausa y se recuerda para seguir después.</summary>
    private void PauseForPreview()
    {
        if (!_isPlaying)
            return;
        Pause();
        _resumeAfterPreview = true;
    }

    private async Task StartPreviewAsync(PreviewBar bar)
    {
        if (_preview is { } previous)
            ResetPreviewBar(previous);
        PauseForPreview();
        _preview = bar;
        _previewPlaying = true;
        _previewVideoReady = false;
        ShowNewSongPicture();
        ActivatePreviewBar(bar);
        bar.Time.Text = "…";   // hasta que empiece a sonar
        _previewVideo?.Hold();   // la anterior no vuelve a sonar mientras se busca y se carga esta
        _previewVideo?.Play();

        // Las de YouTube Music traen su vídeo; el de las de Spotify hay que buscarlo.
        var track = bar.Track;
        string? own = YouTubeMusicLibrary.VideoId(track.Key);
        _previewAlternatives = own is null;   // ya vienen varios: no hay más que buscar
        IReadOnlyList<string> ids = own is not null
            ? [own]
            : await YouTubeLinks.FindVideosAsync(track.Key, track.MainArtist, track.Title);
        if (!IsPreviewing(track))
            return;   // mientras tanto se ha probado otra o se ha cerrado
        if (ids.Count == 0)
        {
            PreviewFailed(track);
            return;
        }

        if (_previewVideo is { } current)
        {
            current.Load(ids, 0);
            return;
        }

        var video = CreatePreviewVideo();
        _previewVideo = video;
        MovePreviewVideo();
        if (!_previewPlaying)
            video.Pause();   // se ha pausado mientras se buscaba
        try
        {
            await video.StartAsync(ids);
        }
        catch (WebView2RuntimeNotFoundException)
        {
            DisposePreview();
            ShowPreviewError("Para escuchar las canciones hace falta WebView2, que trae Microsoft Edge.");
        }
        catch (Exception) when (_previewVideo != video)
        {
            // Se ha cerrado el panel mientras el navegador arrancaba.
        }
    }

    private YouTubeVideo CreatePreviewVideo()
    {
        var video = new YouTubeVideo(controlled: true);
        video.Progress += (_, progress) =>
        {
            // Mientras se arrastra la barra manda el ratón.
            if (_previewVideo != video || _preview is not { } bar || progress.Duration <= 0 || bar.Slider.IsMouseCaptureWithin)
                return;
            SetPreviewTime(bar, progress.Time, progress.Duration);
            bar.Time.Text = Format(TimeSpan.FromSeconds(progress.Time));
            if (bar.Total is { } total)
                total.Text = Format(TimeSpan.FromSeconds(progress.Duration));
        };
        video.Playing += (_, _) =>
        {
            if (_previewVideo != video || _preview is null)
                return;
            _previewVideoReady = true;
            _newSongsFailed = 0;
            ShowNewSongPicture();
        };
        video.Ended += (_, _) =>
        {
            if (_previewVideo != video || _preview is not { } bar)
                return;
            bool wasPlaying = _previewPlaying;
            _previewPlaying = false;   // ▶ la vuelve a poner desde el principio
            SetPreviewIcon(bar, playing: false);
            if (wasPlaying && _newSongBar == bar)
                _ = PlayNextNewSongAsync(bar);
        };
        video.Unavailable += async (_, _) =>
        {
            if (_previewVideo == video && _preview is { } bar)
                await TryOtherPreviewAsync(video, bar.Track);
        };
        return video;
    }

    /// <summary>Su vídeo no se puede ver fuera de YouTube: se prueba con otros de la misma canción, como al reproducirla.</summary>
    private async Task TryOtherPreviewAsync(YouTubeVideo video, OnlineTrack track)
    {
        IReadOnlyList<string> others = [];
        if (!_previewAlternatives)
        {
            _previewAlternatives = true;
            var ids = await YouTubeLinks.FindVideosAsync(track.Key, track.MainArtist, track.Title);
            if (_previewVideo != video || !IsPreviewing(track))
                return;   // mientras tanto se ha probado otra o se ha cerrado
            others = ids.Where(id => id != track.Id).ToList();
        }
        if (others.Count > 0)
        {
            video.Load(others, 0);
            return;
        }
        PreviewFailed(track);
    }

    private void PreviewFailed(OnlineTrack track)
    {
        StopPreview();
        ShowPreviewError($"«{track.Title}» no se puede escuchar aquí");
        // Si la había puesto AutoPlay se pasa a la siguiente, pero no sin fin si no se puede con ninguna.
        if (_newSongAuto && _newSongBar is { } bar && ++_newSongsFailed < MaxNewSongsFailed)
            _ = PlayNextNewSongAsync(bar);
    }

    /// <summary>En el buscador o, si se está probando una del momento, en el aviso de arriba.</summary>
    private void ShowPreviewError(string text)
    {
        if (_newSongBar is not null)
            NewSongStatus.Text = text;
        else if (YouTubeOverlay.IsVisible)
            ShowYouTubeStatus(text, error: true);
        else
            ShowListStatus(text, OnlineSource.YouTubeMusic);
    }

    /// <summary>Se pone música en el reproductor: la prueba se calla y ya no hay nada que reanudar.</summary>
    private void YieldPreview()
    {
        _advanceAfterNewSong = false;
        _resumeAfterPreview = false;
        StopPreview();
    }

    /// <summary>Para la prueba y deja su fila como estaba. La música no vuelve hasta cerrar el panel o la playlist.</summary>
    private void StopPreview()
    {
        if (_preview is not { } bar)
            return;
        _preview = null;
        _previewPlaying = false;
        _previewVideo?.Hold();
        ResetPreviewBar(bar);
        _previewVideoReady = false;
        ShowNewSongPicture();
    }

    /// <summary>Al cerrar el buscador o la playlist: se libera el navegador y sigue la música que sonaba.</summary>
    private void ClosePreview()
    {
        bool resume = _resumeAfterPreview;
        _resumeAfterPreview = false;
        DisposePreview();
        if (resume && !_isPlaying)
            Play();
    }

    private void DisposePreview()
    {
        StopPreview();
        if (_previewVideo is not { } video)
            return;
        _previewVideo = null;
        if (_previewVideoHost is { } host)
            host.Child = null;
        _previewVideoHost = null;
        video.Dispose();
    }
}
