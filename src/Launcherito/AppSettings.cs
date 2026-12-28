using System.IO;
using System.Text.Json;

namespace Launcherito;

/// <summary>Lo que se elige en el programa y se recuerda, en %LOCALAPPDATA%\Launcherito\ajustes.json.</summary>
public sealed class AppSettings
{
    private static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Launcherito", "ajustes.json");

    /// <summary>Al terminar una canción se pone sola la primera recomendada. Activado mientras no se diga lo contrario.</summary>
    public bool AutoPlay { get; set; } = true;

    public static AppSettings Load()
    {
        try
        {
            if (File.Exists(FilePath))
                return JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(FilePath)) ?? new();
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            // Dañado o bloqueado: los de siempre.
        }
        return new();
    }

    public void Save()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
            // Primero a un temporal, para no dejar el archivo a medias si algo falla.
            string temp = FilePath + ".tmp";
            File.WriteAllText(temp, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
            File.Move(temp, FilePath, overwrite: true);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // No se recordará al volver a abrir, pero ahora sí vale.
        }
    }
}
