using System.Buffers.Binary;
using System.Reflection;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace HizliAktar;

/// <summary>Telefon ve PC'nin ortak dili: 4 byte uzunluk + UTF-8 JSON, dosya içeriği ham byte.</summary>
public static class Proto
{
    public const string App = "HizliAktar";
    public const int UdpPort = 47100;
    public const int TcpPort = 47101;
    public const int Buf = 1 << 20;

    public static void Write(Stream s, JsonObject o)
    {
        var body = Encoding.UTF8.GetBytes(o.ToJsonString());
        var head = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(head, body.Length);
        s.Write(head, 0, 4);
        s.Write(body, 0, body.Length);
        s.Flush();
    }

    public static JsonObject Read(Stream s)
    {
        var head = new byte[4];
        s.ReadExactly(head, 0, 4);
        int len = BinaryPrimitives.ReadInt32BigEndian(head);
        if (len < 0 || len > (1 << 20)) throw new IOException("Geçersiz mesaj");
        var body = new byte[len];
        s.ReadExactly(body, 0, len);
        return JsonNode.Parse(Encoding.UTF8.GetString(body))!.AsObject();
    }

    public static string SafeName(string raw)
    {
        var s = raw.Replace('\\', '/');
        s = s[(s.LastIndexOf('/') + 1)..];
        s = Regex.Replace(s, "[\\\\/:*?\"<>|\\x00-\\x1F]", "_").Trim().TrimEnd('.');
        if (s.Length == 0) s = "dosya";
        if (s.Length > 180)
        {
            var ext = Path.GetExtension(s);
            s = s[..150] + (ext.Length is > 0 and < 10 ? ext : "");
        }
        return s;
    }
}

public static class Util
{
    /// <summary>"Klasör/alt/ad.jpg" gibi göreli yolu güvenli parçalara ayırır.</summary>
    public static List<string> SafeSegments(string rel)
    {
        var parts = rel.Replace('\\', '/').Split('/')
            .Select(p => p.Trim())
            .Where(p => p.Length > 0 && p != "." && p != "..")
            .Select(Proto.SafeName)
            .ToList();
        if (parts.Count == 0) parts.Add("dosya");
        return parts.TakeLast(9).ToList();
    }

    public static bool IsUrl(string t)
    {
        t = t.Trim();
        return (t.StartsWith("http://") || t.StartsWith("https://")) && !t.Contains(' ') && !t.Contains('\n');
    }

    public static string Size(long b) =>
        b >= 1L << 30 ? $"{b / 1073741824.0:0.00} GB" :
        b >= 1L << 20 ? $"{b / 1048576.0:0.0} MB" :
        b >= 1024 ? $"{b / 1024.0:0} KB" : $"{b} B";

    public static string Speed(double bps) =>
        bps >= 1048576 ? $"{bps / 1048576:0.0} MB/sn" : $"{bps / 1024:0} KB/sn";

    public static Icon AppIcon()
    {
        try
        {
            using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("HizliAktar.app.ico");
            if (s != null) return new Icon(s);
        }
        catch { }
        return SystemIcons.Application;
    }
}

/// <summary>Teşhis günlüğü: %APPDATA%\HizliAktar\log.txt (en fazla ~300 KB).</summary>
public static class Log
{
    static readonly object gate = new();
    static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "HizliAktar", "log.txt");

    public static void W(string msg)
    {
        try
        {
            lock (gate)
            {
                Directory.CreateDirectory(Path.GetDirectoryName(FilePath)!);
                var fi = new FileInfo(FilePath);
                if (fi.Exists && fi.Length > 300_000)
                {
                    var keep = File.ReadAllText(FilePath);
                    File.WriteAllText(FilePath, keep[^100_000..]);
                }
                File.AppendAllText(FilePath, $"{DateTime.Now:MM-dd HH:mm:ss} {msg}\r\n");
            }
        }
        catch { }
    }
}
