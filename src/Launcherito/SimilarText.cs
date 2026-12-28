using System.Globalization;
using System.Text;

namespace Launcherito;

/// <summary>
/// Parecido entre lo que se escribe en un buscador y un título o un artista, para encontrar algo
/// aunque esté mal escrito ("nitewich" → "Nightwish"). No distingue mayúsculas, tildes ni signos.
/// </summary>
public static class SimilarText
{
    /// <summary>Desde este parecido se enseña una canción como «parecida» (0: nada que ver, 1: igual).</summary>
    public const double Similar = 0.55;

    /// <summary>
    /// De 0 a 1: cuánto se parecen, de media, las palabras buscadas a la palabra más parecida del texto.
    /// También se compara todo junto, por si solo sobra o falta un espacio ("night wish").
    /// </summary>
    public static double Score(string query, string text)
    {
        var wanted = Words(query);
        var words = Words(text);
        if (wanted.Count == 0 || words.Count == 0)
            return 0;

        // Las palabras largas dicen más que "de" o "la": cuentan según sus letras.
        double sum = wanted.Sum(word => word.Length * words.Max(other => WordScore(word, other)));
        double byWords = sum / wanted.Sum(word => word.Length);
        return Math.Max(byWords, WordScore(string.Concat(wanted), string.Concat(words)));
    }

    private static double WordScore(string wanted, string word)
    {
        double whole = Closeness(wanted, word);
        // A medio escribir: se compara con el principio de la palabra, y vale un poco menos.
        return wanted.Length >= 4 && word.Length > wanted.Length
            ? Math.Max(whole, 0.95 * Closeness(wanted, word[..wanted.Length]))
            : whole;
    }

    private static double Closeness(string a, string b) => 1 - (double)Distance(a, b) / Math.Max(a.Length, b.Length);

    /// <summary>Letras que hay que cambiar, poner, quitar o intercambiar con la de al lado para pasar de una a otra.</summary>
    private static int Distance(string a, string b)
    {
        var d = new int[a.Length + 1, b.Length + 1];
        for (int i = 0; i <= a.Length; i++)
            d[i, 0] = i;
        for (int j = 0; j <= b.Length; j++)
            d[0, j] = j;
        for (int i = 1; i <= a.Length; i++)
        {
            for (int j = 1; j <= b.Length; j++)
            {
                int cost = a[i - 1] == b[j - 1] ? 0 : 1;
                d[i, j] = Math.Min(Math.Min(d[i - 1, j] + 1, d[i, j - 1] + 1), d[i - 1, j - 1] + cost);
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1])
                    d[i, j] = Math.Min(d[i, j], d[i - 2, j - 2] + 1);
            }
        }
        return d[a.Length, b.Length];
    }

    private static List<string> Words(string text)
    {
        var simple = new StringBuilder(text.Length);
        foreach (char c in text.Normalize(NormalizationForm.FormD))
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) != UnicodeCategory.NonSpacingMark)
                simple.Append(char.IsLetterOrDigit(c) ? char.ToLowerInvariant(c) : ' ');
        }
        return [.. simple.ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries)];
    }
}
