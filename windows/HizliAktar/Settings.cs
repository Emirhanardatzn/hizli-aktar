using System.Security.Cryptography;
using System.Text.Json;

namespace HizliAktar;

public class Settings
{
    public string Id { get; set; } = Guid.NewGuid().ToString();
    public string Name { get; set; } = Environment.MachineName;
    public List<string> Trusted { get; set; } = new();
    public Dictionary<string, string> TrustedNames { get; set; } = new();
    public string ApSsid { get; set; } = "DIRECT-HA-" + Rand(4);
    public string ApPass { get; set; } = Rand(12);
    public string PairKey { get; set; } = Rand(24);
    public bool OfflineMode { get; set; }
    public string SaveFolder { get; set; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "HizliAktar");
    public string FirewallExe { get; set; } = "";
    public bool FirstRunDone { get; set; }

    static readonly string Dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "HizliAktar");
    static readonly string FilePath = Path.Combine(Dir, "settings.json");
    readonly object gate = new();

    public static Settings Load()
    {
        try
        {
            if (File.Exists(FilePath))
            {
                var s = JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath));
                if (s != null) return s;
            }
        }
        catch { }
        var n = new Settings();
        n.Save();
        return n;
    }

    public void Save()
    {
        lock (gate)
        {
            try
            {
                Directory.CreateDirectory(Dir);
                File.WriteAllText(FilePath, JsonSerializer.Serialize(this, new JsonSerializerOptions { WriteIndented = true }));
            }
            catch { }
        }
    }

    public bool IsTrusted(string id)
    {
        lock (gate) return TrustedNames.ContainsKey(id) || Trusted.Contains(id);
    }

    public void Trust(string id, string name)
    {
        lock (gate)
        {
            TrustedNames[id] = name;
            Trusted.Remove(id);
        }
        Save();
    }

    public void Untrust(string id)
    {
        lock (gate)
        {
            TrustedNames.Remove(id);
            Trusted.Remove(id);
        }
        Save();
    }

    public List<KeyValuePair<string, string>> TrustedList()
    {
        lock (gate)
        {
            var all = TrustedNames.ToList();
            foreach (var id in Trusted) if (!TrustedNames.ContainsKey(id)) all.Add(new(id, "Cihaz"));
            return all.OrderBy(kv => kv.Value, StringComparer.CurrentCultureIgnoreCase).ToList();
        }
    }

    static string Rand(int n)
    {
        const string chars = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        var c = new char[n];
        for (int i = 0; i < n; i++) c[i] = chars[RandomNumberGenerator.GetInt32(chars.Length)];
        return new string(c);
    }
}
