using System.Net;
using System.Net.Sockets;
using System.Text.Json.Nodes;

namespace HizliAktar;

/// <summary>Gelen dosyaları dinler ve kaydeder.</summary>
public class TransferServer
{
    readonly Settings st;
    readonly TransferList list;
    readonly Discovery disco;
    readonly Func<IncomingOffer, Task<(bool Ok, bool Always)>> ask;
    TcpListener? listener;

    public TransferServer(Settings st, TransferList list, Discovery disco, Func<IncomingOffer, Task<(bool Ok, bool Always)>> ask)
    {
        this.st = st; this.list = list; this.disco = disco; this.ask = ask;
    }

    public void Start()
    {
        listener = new TcpListener(IPAddress.Any, Proto.TcpPort);
        listener.Start();
        _ = Task.Run(AcceptLoop);
    }

    async Task AcceptLoop()
    {
        while (true)
        {
            TcpClient c;
            try { c = await listener!.AcceptTcpClientAsync(); }
            catch { break; }
            _ = Task.Run(() => Handle(c));
        }
    }

    async Task Handle(TcpClient c)
    {
        using (c)
        {
            try
            {
                c.NoDelay = true;
                c.ReceiveBufferSize = 4 << 20;
                var ns = c.GetStream();
                var inp = new BufferedStream(ns, Proto.Buf);
                var first = Proto.Read(inp);
                switch ((string?)first["t"])
                {
                    case "hello":
                        Proto.Write(ns, new JsonObject
                        {
                            ["t"] = "hello", ["id"] = st.Id, ["name"] = st.Name, ["os"] = "windows", ["port"] = Proto.TcpPort,
                        });
                        break;
                    case "offer":
                        var ip = (c.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "";
                        await Receive(first, inp, ns, ip);
                        break;
                }
            }
            catch { }
        }
    }

    async Task Receive(JsonObject offer, Stream inp, Stream outp, string ip)
    {
        var sid = (string)offer["id"]!;
        var sname = (string?)offer["name"] ?? "Cihaz";
        var files = offer["files"]!.AsArray()
            .Select(f => ((string)f!["n"]!, (long)f["s"]!))
            .ToList();

        if (ip.Length > 0)
            disco.Upsert(new Peer { Id = sid, Name = sname, Os = (string?)offer["os"] ?? "?", Ip = ip, Sticky = true });

        bool ok;
        var key = (string?)offer["key"];
        if (key != null && key == st.PairKey) { st.Trust(sid, sname); ok = true; }
        else if (st.IsTrusted(sid)) ok = true;
        else
        {
            var (a, always) = await ask(new IncomingOffer(sname, files));
            ok = a;
            if (a && always) st.Trust(sid, sname);
        }

        if (!ok)
        {
            Proto.Write(outp, new JsonObject { ["t"] = "reject" });
            return;
        }
        Proto.Write(outp, new JsonObject { ["t"] = "accept" });

        var tr = list.New(true, sname, files.Sum(f => f.Item2), files.Count);
        try
        {
            Directory.CreateDirectory(st.SaveFolder);
            var buf = new byte[Proto.Buf];
            while (true)
            {
                var m = Proto.Read(inp);
                var t = (string?)m["t"];
                if (t == "file")
                {
                    var name = Proto.SafeName((string)m["n"]!);
                    long size = (long)m["s"]!;
                    tr.Current = name;
                    var path = UniquePath(st.SaveFolder, name);
                    var part = path + ".part";
                    try
                    {
                        using (var fs = new FileStream(part, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 20))
                        {
                            long left = size;
                            while (left > 0)
                            {
                                int r = inp.Read(buf, 0, (int)Math.Min(buf.Length, left));
                                if (r <= 0) throw new EndOfStreamException("Bağlantı koptu");
                                fs.Write(buf, 0, r);
                                left -= r;
                                tr.Add(r);
                            }
                        }
                        File.Move(part, path);
                        tr.Saved.Add(path);
                        tr.FilesDone++;
                    }
                    catch
                    {
                        try { File.Delete(part); } catch { }
                        throw;
                    }
                }
                else if (t == "end")
                {
                    Proto.Write(outp, new JsonObject { ["t"] = "done" });
                    tr.Finish(true, null);
                    return;
                }
                else throw new IOException("Beklenmeyen mesaj");
            }
        }
        catch (Exception e)
        {
            tr.Finish(false, e.Message);
        }
    }

    static readonly object nameLock = new();

    static string UniquePath(string dir, string name)
    {
        lock (nameLock)
        {
            var p = Path.Combine(dir, name);
            var baseName = Path.GetFileNameWithoutExtension(name);
            var ext = Path.GetExtension(name);
            int i = 1;
            while (File.Exists(p) || File.Exists(p + ".part"))
                p = Path.Combine(dir, $"{baseName} ({i++}){ext}");
            // yer tut
            File.WriteAllBytes(p + ".part", Array.Empty<byte>());
            return p;
        }
    }
}

public static class TransferClient
{
    public static async Task Send(Settings st, Peer peer, List<string> paths, TransferList list)
    {
        var files = paths.Select(p => new FileInfo(p)).Where(f => f.Exists).ToList();
        var tr = list.New(false, peer.Name, files.Sum(f => f.Length), files.Count);
        tr.Saved.AddRange(files.Select(f => f.FullName));
        tr.Status = "Karşı tarafın onayı bekleniyor…";
        try
        {
            using var c = new TcpClient { NoDelay = true, SendBufferSize = 4 << 20 };
            using (var t = new CancellationTokenSource(6000)) await c.ConnectAsync(peer.Ip, peer.Port, t.Token);
            var ns = c.GetStream();
            var arr = new JsonArray();
            foreach (var f in files) arr.Add(new JsonObject { ["n"] = f.Name, ["s"] = f.Length });
            Proto.Write(ns, new JsonObject
            {
                ["t"] = "offer", ["id"] = st.Id, ["name"] = st.Name, ["os"] = "windows", ["files"] = arr,
            });

            c.ReceiveTimeout = 130_000;
            var r = Proto.Read(ns);
            if ((string?)r["t"] != "accept")
            {
                tr.Finish(false, "Karşı taraf reddetti");
                return;
            }
            c.ReceiveTimeout = 60_000;
            tr.Status = null;

            var buf = new byte[Proto.Buf];
            foreach (var f in files)
            {
                tr.Current = f.Name;
                Proto.Write(ns, new JsonObject { ["t"] = "file", ["n"] = f.Name, ["s"] = f.Length });
                using (var fs = new FileStream(f.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 1 << 20, FileOptions.SequentialScan))
                {
                    long left = f.Length;
                    while (left > 0)
                    {
                        int n = fs.Read(buf, 0, (int)Math.Min(buf.Length, left));
                        if (n <= 0) throw new IOException("Dosya okunamadı: " + f.Name);
                        ns.Write(buf, 0, n);
                        left -= n;
                        tr.Add(n);
                    }
                }
                tr.FilesDone++;
            }
            Proto.Write(ns, new JsonObject { ["t"] = "end" });
            var d = Proto.Read(ns);
            tr.Finish((string?)d["t"] == "done", null);
        }
        catch (Exception e)
        {
            tr.Finish(false, e.Message);
        }
    }
}
