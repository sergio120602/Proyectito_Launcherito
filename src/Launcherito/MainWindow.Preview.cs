using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Microsoft.Web.WebView2.Core;

namespace Launcherito;

/// <summary>
/// El pequeño reproductor que lleva cada canción en el buscador de YouTube: para escucharla antes de
/// decidir si se guarda. Usa su propio vídeo oculto, no toca la lista de reproducción ni «Tus
/// canciones», y mientras tanto la música que sonaba se queda en pausa (vuelve al cerrar el panel).
/// </summary>
public partial class MainWindow
{
    private static readonly Brush PreviewFill = Frozen(new SolidColorBrush(Color.FromRgb(0x0B, 0x0B, 0x0B)));

    /// <summary>Los controles de una fila.</summary>
    private sealed record PreviewBar(OnlineTrack Track, Button Button, Slider Slider, TextBlock Time);

    private PreviewBar? _preview;          // la fila que se está probando
    private bool _previewPlaying;
    private bool _previewUpdating;         // la barra la mueve el vídeo, no el usuario
    private bool _previewAlternatives;     // su vídeo no se deja ver fuera de YouTube: se prueban otros
    private bool _resumeAfterPreview;      // sonaba música antes de probar
    private YouTubeVideo? _previewVideo;   // se reutiliza de una fila a otra; se libera al cerrar el panel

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
        bar.Time.Text = bar.Track.Duration > TimeSpan.Zero ? Format(bar.Track.Duration) : "";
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
        _previewAlternatives = false;
        SetPreviewIcon(bar, playing: true);
        bar.Slider.IsEnabled = true;
        bar.Slider.Opacity = 1;
        bar.Time.Text = "…";   // hasta que empiece a sonar

        if (_previewVideo is { } current)
        {
            current.Hold();   // la anterior no vuelve a sonar mientras se carga esta
            current.Play();
            current.Load([bar.Track.Id], 0);
            return;
        }

        var video = CreatePreviewVideo();
        _previewVideo = video;
        PreviewVideoHost.Child = video.View;
        try
        {
            await video.StartAsync([bar.Track.Id]);
        }
        catch (WebView2RuntimeNotFoundException)
        {
            DisposePreview();
            ShowYouTubeStatus("Para escuchar las canciones hace falta WebView2, que trae Microsoft Edge.", error: true);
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
        };
        video.Ended += (_, _) =>
        {
            if (_previewVideo != video || _preview is not { } bar)
                return;
            _previewPlaying = false;   // ▶ la vuelve a poner desde el principio
            SetPreviewIcon(bar, playing: false);
        };
        video.Unavailable += async (_, _) =>
        {
            if (_previewVideo == video && _preview is { } bar)
                await TryOtherPreviewAsync(video, bar);
        };
        return video;
    }

    /// <summary>Su vídeo no se puede ver fuera de YouTube: se prueba con otros de la misma canción, como al reproducirla.</summary>
    private async Task TryOtherPreviewAsync(YouTubeVideo video, PreviewBar bar)
    {
        IReadOnlyList<string> others = [];
        if (!_previewAlternatives)
        {
            _previewAlternatives = true;
            var ids = await YouTubeLinks.FindVideosAsync(bar.Track.Key, bar.Track.MainArtist, bar.Track.Title);
            if (_previewVideo != video || _preview != bar)
                return;   // mientras tanto se ha probado otra o se ha cerrado
            others = ids.Where(id => id != bar.Track.Id).ToList();
        }
        if (others.Count > 0)
        {
            video.Load(others, 0);
            return;
        }
        StopPreview();
        ShowYouTubeStatus($"«{bar.Track.Title}» no se puede escuchar aquí: su autor no deja verla fuera de YouTube o no hay conexión.",
                          error: true);
    }

    /// <summary>Para la prueba y deja su fila como estaba. La música no vuelve hasta cerrar el panel.</summary>
    private void StopPreview()
    {
        if (_preview is not { } bar)
            return;
        _preview = null;
        _previewPlaying = false;
        _previewVideo?.Hold();
        ResetPreviewBar(bar);
    }

    /// <summary>Al cerrar el buscador: se libera el navegador y sigue la música que sonaba.</summary>
    private void ClosePreview()
    {
        DisposePreview();
        if (_resumeAfterPreview && !_isPlaying)
            Play();
        _resumeAfterPreview = false;
    }

    private void DisposePreview()
    {
        StopPreview();
        if (_previewVideo is not { } video)
            return;
        _previewVideo = null;
        PreviewVideoHost.Child = null;
        video.Dispose();
    }
}
