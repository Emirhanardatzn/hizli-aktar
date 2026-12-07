using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace HizliAktar;

/// <summary>Gelen dosyaları dinler; şifreli kanal, iptal, kaldığı yerden devam ve klasör yapısı destekli.</summary>
public class TransferServer
{
    readonly Settings st;
    readonly TransferList list;
    readonly Discovery disco;
    readonly Func<IncomingOffer, Task<(bool Ok, bool Always)>> ask;
    readonly Action<string, string> onText;
    readonly Dictionary<string, (DateTime Until, HashSet<string> Keys)> accepted = new();
    TcpListener? listener;

    record OfferFile(string Path, long Size, string Key);

    public TransferServer(Settings st, TransferList list, Discovery disco,
        Func<IncomingOffer, Task<(bool Ok, bool Always)>> ask, Action<string, string> onText)
    {
        this.st = st; this.list = list; this.disco = disco; this.ask = ask; this.onText = onText;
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
                c.ReceiveTimeout = 20_000;
                var ns = c.GetStream();
                var inp = new BufferedStream(ns, Proto.Buf + (64 << 10));
                var first = Proto.Read(inp);
                if ((string?)first["t"] != "hello") Log.W($"Gelen bağlantı: {c.Client.RemoteEndPoint} {(string?)first["t"]}");
                switch ((string?)first["t"])
                {
                    case "hello":
                        Proto.Write(ns, disco.Hello());
                        if ((string?)first["id"] is string peerId && !string.IsNullOrWhiteSpace(peerId) && peerId != st.Id &&
                            c.Client.RemoteEndPoint is IPEndPoint remote && (int?)first["port"] == Proto.TcpPort)
                        {
                            disco.Upsert(new Peer { Id = peerId, Name = (string?)first["name"] ?? "Cihaz",
                                Os = (string?)first["os"] ?? "?", Ip = remote.Address.ToString() });
                        }
                        break;
                    case "key":
                        var ip = (c.Client.RemoteEndPoint as IPEndPoint)?.Address.ToString() ?? "";
                        await Session(c, first, inp, ns, ip);
                        break;
                }
            }
            catch { }
        }
    }

    bool WasRecentlyAccepted(string id, HashSet<string> keys)
    {
        lock (accepted)
            return keys.Count > 0 && accepted.TryGetValue(id, out var e) && DateTime.UtcNow < e.Until && keys.IsSubsetOf(e.Keys);
    }

    void RememberAccepted(string id, HashSet<string> keys)
    {
        if (keys.Count == 0) return;
        lock (accepted)
        {
            var set = accepted.TryGetValue(id, out var e) ? e.Keys : new HashSet<string>();
            set.UnionWith(keys);
            accepted[id] = (DateTime.UtcNow.AddMinutes(30), set);
        }
    }

    async Task Session(TcpClient c, JsonObject k, Stream inp, Stream outp, string ip)
    {
        var cid = (string)k["id"]!;
        var cname = (string?)k["name"] ?? "Cihaz";
        if (ip.Length > 0)
            disco.Upsert(new Peer { Id = cid, Name = cname, Os = (string?)k["os"] ?? "?", Ip = ip, LastSeen = DateTime.UtcNow });

        // Ortak sır: önce "bağ", sonra QR eşleşmesi, yoksa şifreli ama doğrulanmamış
        var want = (string?)k["psk"] ?? "none";
        var bond = st.BondFor(cid);
        var agreed = want == "bond" && bond != null ? "bond" : want == "pair" ? "pair" : "none";
        var psk = agreed switch
        {
            "bond" => bond!,
            "pair" => Encoding.UTF8.GetBytes(st.PairKey),
            _ => Array.Empty<byte>(),
        };
        using var ecdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var nS = Crypto.Random(16);
        Proto.Write(outp, new JsonObject
        {
            ["t"] = "key", ["v"] = 2, ["id"] = st.Id, ["name"] = st.Name, ["os"] = "windows",
            ["pub"] = Convert.ToBase64String(ecdh.ExportSubjectPublicKeyInfo()), ["n"] = Convert.ToBase64String(nS), ["psk"] = agreed,
        });
        var keys = Crypto.Derive(ecdh, Convert.FromBase64String((string)k["pub"]!), Convert.FromBase64String((string)k["n"]!), nS, psk);
        using var ch = new SecureChannel(inp, outp, keys.S2C, keys.C2S);

        var offer = ch.RecvJson();   // ortak sır uyuşmazsa burada düşer
        if ((string?)offer["t"] != "offer") return;
        var files = (offer["files"] as JsonArray ?? new JsonArray())
            .Select(f => new OfferFile((string)f!["p"]!, (long)f["s"]!, (string?)f["k"] ?? ""))
            .ToList();
        var text = (string?)offer["text"];
        if (string.IsNullOrEmpty(text)) text = null;
        bool verified = agreed != "none";
        var offsets = files.Select(f => ResumeOffset(cid, f)).ToList();
        var keySet = files.Select(f => f.Key).Where(x => x.Length > 0).ToHashSet();

        // QR ile eşleşmiş telefon zaten "cihazım" sayılır
        if (agreed == "pair") st.Trust(cid, cname);
        bool always = false;
        bool auto = (verified && st.IsTrusted(cid)) || (files.Count > 0 && WasRecentlyAccepted(cid, keySet));
        if (!auto)
        {
            var (ok, alw) = await ask(new IncomingOffer(cname,
                files.Select(f => (Util.SafeSegments(f.Path).Last(), f.Size)).ToList(), text, keys.Code));
            if (!ok)
            {
                ch.SendJson(new JsonObject { ["t"] = "reject" });
                return;
            }
            always = alw;
        }
        RememberAccepted(cid, keySet);

        var acc = new JsonObject { ["t"] = "accept", ["off"] = new JsonArray(offsets.Select(o => (JsonNode)o).ToArray()) };
        // "Hep kabul et" ya da doğrulanmış ilk oturumda bağ kur: sonraki aktarımlar sorusuz ve doğrulanmış olur
        if (always || (verified && bond == null) || (st.IsTrusted(cid) && bond == null))
        {
            var nb = Crypto.Random(32);
            st.SetBond(cid, nb);
            st.Trust(cid, cname);
            acc["bond"] = Convert.ToBase64String(nb);
        }
        ch.SendJson(acc);

        if (text != null) onText(cname, text);

        var tr = list.New(true, cname, files.Sum(f => f.Size), files.Count);
        tr.Text = text;
        tr.Code = keys.Code;
        tr.ResetTo(offsets.Sum());
        tr.CancelHook = () =>
        {
            try { ch.SendJson(new JsonObject { ["t"] = "cancel" }); } catch { }
            try { c.Close(); } catch { }
        };
        OfferFile? current = null;
        try
        {
            c.ReceiveTimeout = 60_000;
            while (true)
            {
                var m = ch.RecvJson();
                switch ((string?)m["t"])
                {
                    case "file":
                        int i = (int)m["i"]!;
                        current = files[i];
                        var path = ReceiveFile(cid, current, offsets[i], ch, tr);
                        tr.Saved.Add(path);
                        tr.FilesDone++;
                        current = null;
                        break;
                    case "end":
                        ch.SendJson(new JsonObject { ["t"] = "done" });
                        tr.Finish(true, null);
                        return;
                    case "cancel":
                        if (current != null) DropPartial(cid, current);
                        tr.Finish(false, "Gönderen iptal etti");
                        return;
                    default:
                        throw new IOException("Beklenmeyen mesaj");
                }
            }
        }
        catch
        {
            if (tr.CancelRequested)
            {
                if (current != null) DropPartial(cid, current);
                tr.Finish(false, "İptal edildi");
            }
            else tr.Finish(false, "Bağlantı koptu. Gönderen tekrar denerse kaldığı yerden devam eder.");
        }
    }

    // ───────────── Klasör yapısı ve kaldığı yerden devam ─────────────

    (string Dir, string Name) Target(OfferFile f)
    {
        var segs = Util.SafeSegments(f.Path);
        var dir = st.SaveFolder;
        foreach (var d in segs.Take(segs.Count - 1)) dir = Path.Combine(dir, d);
        return (dir, segs.Last());
    }

    string PartPath(string cid, OfferFile f)
    {
        var (dir, name) = Target(f);
        var tag = Crypto.Hex(SHA256.HashData(Encoding.UTF8.GetBytes(cid + "|" + f.Key + "|" + f.Path)), 5);
        return Path.Combine(dir, $"{name}.{tag}.part");
    }

    long ResumeOffset(string cid, OfferFile f)
    {
        if (f.Key.Length == 0) return 0;
        try
        {
            var p = PartPath(cid, f);
            return File.Exists(p) ? Math.Min(new FileInfo(p).Length, f.Size) : 0;
        }
        catch { return 0; }
    }

    void DropPartial(string cid, OfferFile f)
    {
        try { File.Delete(PartPath(cid, f)); } catch { }
    }

    string ReceiveFile(string cid, OfferFile f, long offset, SecureChannel ch, Transfer tr)
    {
        var (dir, name) = Target(f);
        Directory.CreateDirectory(dir);
        tr.Current = name;
        var part = PartPath(cid, f);
        long start = File.Exists(part) ? Math.Min(offset, new FileInfo(part).Length) : 0;
        using (var fs = new FileStream(part, FileMode.OpenOrCreate, FileAccess.Write, FileShare.None, 1 << 20))
        {
            fs.Seek(start, SeekOrigin.Begin);
            long left = f.Size - start;
            while (left > 0)
            {
                var fr = ch.Recv();
                if (fr.Type == SecureChannel.J)
                {
                    var m = JsonNode.Parse(Encoding.UTF8.GetString(fr.Buf, fr.Off, fr.Len));
                    throw new IOException((string?)m?["t"] == "cancel" ? "Gönderen iptal etti" : "Beklenmeyen mesaj");
                }
                int n = (int)Math.Min(fr.Len, left);
                fs.Write(fr.Buf, fr.Off, n);
                left -= n;
                tr.Add(n);
            }
            fs.SetLength(f.Size);
        }
        var final = UniquePath(dir, name);
        File.Move(part, final);
        return final;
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
            while (File.Exists(p)) p = Path.Combine(dir, $"{baseName} ({i++}){ext}");
            return p;
        }
    }
}

/// <summary>Gönderen taraf: şifreli kanal, iptal, kopunca 3 kez kaldığı yerden yeniden deneme.</summary>
public static class TransferClient
{
    enum Result { Done, Rejected, Cancelled, RemoteCancel, Failed }

    class CancelledException : Exception { }

    static string ResumeKey(Settings st, FileInfo f) =>
        Crypto.Hex(SHA256.HashData(Encoding.UTF8.GetBytes($"{st.Id}|{f.FullName}|{f.Length}|{f.LastWriteTimeUtc.Ticks}")), 8);

    public static async Task Send(Settings st, Discovery disco, Peer peer0, List<PendingFile> items, string? text, TransferList list)
    {
        var files = items.Select(p => (Info: new FileInfo(p.Full), p.Rel)).Where(x => x.Info.Exists).ToList();
        var tr = list.New(false, peer0.Name, files.Sum(f => f.Info.Length), files.Count);
        tr.Text = text;
        tr.Saved.AddRange(files.Select(f => f.Info.FullName));
        int attempt = 0;
        string lastError = "Bağlantı kurulamadı";
        while (true)
        {
            var peer = disco.Get(peer0.Id) ?? peer0;
            Result res;
            try { res = await Once(st, peer, files, text, tr); }
            catch (CancelledException) { res = Result.Cancelled; }
            catch (Exception e)
            {
                lastError = e is SocketException or IOException ? "Bağlantı koptu" : e.Message;
                res = tr.CancelRequested ? Result.Cancelled : Result.Failed;
            }
            switch (res)
            {
                case Result.Done: tr.Finish(true, null); return;
                case Result.Rejected: tr.Finish(false, "Karşı taraf reddetti"); return;
                case Result.Cancelled: tr.Finish(false, "İptal edildi"); return;
                case Result.RemoteCancel: tr.Finish(false, "Karşı taraf durdurdu"); return;
                default:
                    if (attempt >= 3 || tr.CancelRequested) { tr.Finish(false, lastError); return; }
                    attempt++;
                    tr.Status = $"Bağlantı koptu, kaldığı yerden yeniden deneniyor ({attempt}/3)…";
                    await Task.Delay(2000);
                    if (tr.CancelRequested) { tr.Finish(false, "İptal edildi"); return; }
                    break;
            }
        }
    }

    static async Task<Result> Once(Settings st, Peer peer, List<(FileInfo Info, string Rel)> files, string? text, Transfer tr)
    {
        using var c = new TcpClient { NoDelay = true, SendBufferSize = 4 << 20 };
        SecureChannel? ch = null;
        tr.CancelHook = () =>
        {
            try { ch?.SendJson(new JsonObject { ["t"] = "cancel" }); } catch { }
            try { c.Close(); } catch { }
        };
        if (tr.CancelRequested) throw new CancelledException();
        using (var t = new CancellationTokenSource(6000)) await c.ConnectAsync(IPAddress.Parse(peer.Ip), peer.Port, t.Token);
        var ns = c.GetStream();
        var inp = new BufferedStream(ns, 64 << 10);

        var bond = st.BondFor(peer.Id);
        var want = bond != null ? "bond" : "pair";   // telefon QR ile eşleştiyse "pair" anahtarını bilir
        using var ecdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        var nC = Crypto.Random(16);
        Proto.Write(ns, new JsonObject
        {
            ["t"] = "key", ["v"] = 2, ["id"] = st.Id, ["name"] = st.Name, ["os"] = "windows",
            ["pub"] = Convert.ToBase64String(ecdh.ExportSubjectPublicKeyInfo()), ["n"] = Convert.ToBase64String(nC), ["psk"] = want,
        });
        c.ReceiveTimeout = 15_000;
        var sk = Proto.Read(inp);
        if ((string?)sk["t"] != "key") throw new IOException("Telefondaki uygulama güncel değil, ikisini de güncelle");
        var agreed = (string?)sk["psk"] ?? "none";
        var psk = agreed switch
        {
            "bond" => bond ?? throw new IOException("Güvenlik anahtarı uyuşmadı"),
            "pair" => Encoding.UTF8.GetBytes(st.PairKey),
            _ => Array.Empty<byte>(),
        };
        var keys = Crypto.Derive(ecdh, Convert.FromBase64String((string)sk["pub"]!), nC, Convert.FromBase64String((string)sk["n"]!), psk);
        ch = new SecureChannel(inp, ns, keys.C2S, keys.S2C);
        using var chd = ch;
        tr.Code = keys.Code;
        tr.Status = agreed == "none" ? $"Karşı tarafın onayı bekleniyor. Doğrulama kodu: {keys.Code}" : "Karşı tarafın onayı bekleniyor…";

        var arr = new JsonArray();
        foreach (var f in files)
            arr.Add(new JsonObject { ["p"] = f.Rel, ["s"] = f.Info.Length, ["k"] = ResumeKey(st, f.Info) });
        var offer = new JsonObject { ["t"] = "offer", ["files"] = arr };
        if (text != null) offer["text"] = text;
        ch.SendJson(offer);

        c.ReceiveTimeout = 130_000;
        var r = ch.RecvJson();
        switch ((string?)r["t"])
        {
            case "reject": return Result.Rejected;
            case "cancel": return Result.RemoteCancel;
            case "accept": break;
            default: throw new IOException("Beklenmeyen cevap");
        }
        if (r["bond"] is JsonValue bv && bv.TryGetValue<string>(out var b64) && b64.Length > 0)
        {
            st.SetBond(peer.Id, Convert.FromBase64String(b64));
            st.Trust(peer.Id, peer.Name);
        }
        var offArr = r["off"] as JsonArray;
        var offsets = files.Select((f, i) => Math.Clamp(offArr != null && i < offArr.Count ? (long?)offArr[i] ?? 0 : 0, 0, f.Info.Length)).ToList();
        tr.ResetTo(offsets.Sum());
        tr.Status = null;
        c.ReceiveTimeout = 60_000;

        var buf = new byte[Proto.Buf];
        int frames = 0;
        for (int i = 0; i < files.Count; i++)
        {
            var f = files[i];
            tr.Current = Path.GetFileName(f.Rel);
            ch.SendJson(new JsonObject { ["t"] = "file", ["i"] = i });
            using (var fs = new FileStream(f.Info.FullName, FileMode.Open, FileAccess.Read, FileShare.ReadWrite, 1 << 20, FileOptions.SequentialScan))
            {
                fs.Seek(offsets[i], SeekOrigin.Begin);
                long left = f.Info.Length - offsets[i];
                while (left > 0)
                {
                    if (tr.CancelRequested) throw new CancelledException();
                    int n = fs.Read(buf, 0, (int)Math.Min(buf.Length, left));
                    if (n <= 0) throw new IOException("Dosya okunamadı: " + f.Info.Name);
                    ch.Send(SecureChannel.D, buf, 0, n);
                    left -= n;
                    tr.Add(n);
                    if (++frames % 8 == 0 && ns.DataAvailable)
                    {
                        var m = ch.RecvJson();
                        if ((string?)m["t"] == "cancel") return Result.RemoteCancel;
                    }
                }
            }
            tr.FilesDone++;
        }
        ch.SendJson(new JsonObject { ["t"] = "end" });
        var d = ch.RecvJson();
        return (string?)d["t"] switch
        {
            "done" => Result.Done,
            "cancel" => Result.RemoteCancel,
            _ => Result.Failed,
        };
    }
}
