using System.Security.Cryptography;
using System.Text.Json;

namespace HizliAktar;

public class Settings
{
    public string Id { get; set; } = Guid.NewGuid().ToString();
    public string Name { get; set; } = Environment.MachineName;
    public List<string> Trusted { get; set; } = new();
    public Dictionary<string, string> TrustedNames { get; set; } = new();
    public Dictionary<string, string> Bonds { get; set; } = new();
    public string ApSsid { get; set; } = "DIRECT-HA-" + Rand(4);
    public string ApPass { get; set; } = Rand(12);
    public string PairKey { get; set; } = Rand(24);
    public bool OfflineDisabled { get; set; }
    [System.Text.Json.Serialization.JsonIgnore] public bool OfflineMode { get => !OfflineDisabled; set => OfflineDisabled = !value; }
    public string SaveFolder { get; set; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "HizliAktar");
    public string FirewallExe { get; set; } = "";
    public bool FirstRunDone { get; set; }
    public bool FirewallPortsDone { get; set; }
    public List<string> LastIps { get; set; } = new();

    public void RememberIp(string ip)
    {
        lock (gate)
        {
            if (LastIps.Count > 0 && LastIps[0] == ip) return;
            LastIps.Remove(ip);
            LastIps.Insert(0, ip);
            if (LastIps.Count > 8) LastIps.RemoveRange(8, LastIps.Count - 8);
        }
        Save();
    }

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
            Bonds.Remove(id);
        }
        Save();
    }

    public byte[]? BondFor(string id)
    {
        lock (gate)
        {
            if (!Bonds.TryGetValue(id, out var b)) return null;
            try { return Convert.FromBase64String(b); } catch { return null; }
        }
    }

    public void SetBond(string id, byte[] secret)
    {
        lock (gate) Bonds[id] = Convert.ToBase64String(secret);
        Save();
    }

    /// <summary>Eski sürümden adsız kalan cihazın adını güncelle.</summary>
    public void RefreshTrustedName(string id, string name)
    {
        bool changed = false;
        lock (gate)
        {
            if ((TrustedNames.TryGetValue(id, out var n) && n != name) || Trusted.Contains(id))
            {
                TrustedNames[id] = name;
                Trusted.Remove(id);
                changed = true;
            }
        }
        if (changed) Save();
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
