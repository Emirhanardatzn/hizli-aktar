using System.Diagnostics;

namespace HizliAktar;

public class Peer
{
    public required string Id { get; init; }
    public required string Name { get; init; }
    public required string Os { get; init; }
    public required string Ip { get; init; }
    public int Port { get; init; } = Proto.TcpPort;
    public DateTime LastSeen { get; set; } = DateTime.UtcNow;
}

public record PendingFile(string Full, string Rel);

public record IncomingOffer(string SenderName, List<(string Name, long Size)> Files, string? Text = null, string? Code = null)
{
    public long Total => Files.Sum(f => f.Size);
}

public class Transfer
{
    public int Id { get; init; }
    public bool Incoming { get; init; }
    public string Peer { get; init; } = "";
    public long Total { get; init; }
    public int Count { get; init; }

    long done;
    public long Done => Interlocked.Read(ref done);
    public int FilesDone;
    public string Current = "";
    public string? Status;
    public bool Finished;
    public bool Success;
    public string? Error;
    public List<string> Saved = new();
    Stopwatch? sw;

    public string? Code;
    public string? Text;
    public volatile bool CancelRequested;
    public Action? CancelHook;
    long baseDone;

    public void Add(int n)
    {
        sw ??= Stopwatch.StartNew();
        Interlocked.Add(ref done, n);
    }

    /// <summary>Devam ederken önceden aktarılan kısmı say, hızı bozmadan.</summary>
    public void ResetTo(long v)
    {
        Interlocked.Exchange(ref done, v);
        baseDone = v;
        sw = null;
    }

    public void Cancel()
    {
        CancelRequested = true;
        try { CancelHook?.Invoke(); } catch { }
    }

    public double Speed => sw == null ? 0 : (Done - baseDone) / Math.Max(0.05, sw.Elapsed.TotalSeconds);

    public int Percent => Total <= 0 ? (Finished ? 100 : 0) : (int)Math.Min(100, Done * 100 / Total);

    internal TransferList? Owner;

    public void Finish(bool ok, string? err)
    {
        if (Finished) return;
        sw?.Stop();
        Success = ok;
        Error = err;
        Finished = true;
        Owner?.RaiseFinished(this);
    }
}

public class TransferList
{
    readonly List<Transfer> items = new();
    int nextId = 1;
    public event Action<Transfer>? Finished;

    public Transfer New(bool incoming, string peer, long total, int count)
    {
        lock (items)
        {
            var t = new Transfer { Id = nextId++, Incoming = incoming, Peer = peer, Total = total, Count = count, Owner = this };
            items.Add(t);
            return t;
        }
    }

    public Transfer? Get(int id)
    {
        lock (items) return items.FirstOrDefault(t => t.Id == id);
    }

    public List<Transfer> Snapshot()
    {
        lock (items) return items.ToList();
    }

    public List<int> RemoveFinished()
    {
        lock (items)
        {
            var ids = items.Where(t => t.Finished).Select(t => t.Id).ToList();
            items.RemoveAll(t => t.Finished);
            return ids;
        }
    }

    internal void RaiseFinished(Transfer t) => Finished?.Invoke(t);
}
