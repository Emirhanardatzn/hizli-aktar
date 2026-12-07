using System.Text.Json;

namespace HizliAktar;

public class HistoryFile
{
    public string Name { get; set; } = "";
    public long Size { get; set; }
    public string Path { get; set; } = "";
}

public class HistoryEntry
{
    public long Id { get; set; }
    public DateTime Time { get; set; }
    public bool Incoming { get; set; }
    public string Peer { get; set; } = "";
    public bool Success { get; set; }
    public List<HistoryFile> Files { get; set; } = new();
}

/// <summary>Gönderim geçmişi: son 300 aktarım, %AppData%\HizliAktar\history.json.</summary>
public class HistoryStore
{
    static readonly string FilePath = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "HizliAktar", "history.json");
    readonly object gate = new();
    List<HistoryEntry> entries;

    public HistoryStore()
    {
        try
        {
            entries = File.Exists(FilePath)
                ? JsonSerializer.Deserialize<List<HistoryEntry>>(File.ReadAllText(FilePath)) ?? new()
                : new();
        }
        catch { entries = new(); }
    }

    public List<HistoryEntry> All()
    {
        lock (gate) return entries.ToList();
    }

    public HistoryEntry? Get(long id)
    {
        lock (gate) return entries.FirstOrDefault(e => e.Id == id);
    }

    public void Add(Transfer t)
    {
        var files = t.Saved.Select(p =>
        {
            long len = 0;
            try { len = new FileInfo(p).Length; } catch { }
            return new HistoryFile { Name = System.IO.Path.GetFileName(p), Size = len, Path = p };
        }).ToList();
        if (files.Count == 0) return;
        lock (gate)
        {
            var id = DateTime.UtcNow.Ticks;
            if (entries.Count > 0 && entries[0].Id >= id) id = entries[0].Id + 1;
            entries.Insert(0, new HistoryEntry
            {
                Id = id, Time = DateTime.Now, Incoming = t.Incoming, Peer = t.Peer, Success = t.Success, Files = files,
            });
            if (entries.Count > 300) entries.RemoveRange(300, entries.Count - 300);
            Save();
        }
    }

    public void Clear()
    {
        lock (gate)
        {
            entries.Clear();
            Save();
        }
    }

    void Save()
    {
        try
        {
            Directory.CreateDirectory(System.IO.Path.GetDirectoryName(FilePath)!);
            File.WriteAllText(FilePath, JsonSerializer.Serialize(entries));
        }
        catch { }
    }
}
