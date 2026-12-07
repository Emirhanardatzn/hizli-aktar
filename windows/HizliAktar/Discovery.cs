using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;

namespace HizliAktar;

/// <summary>
/// Yakındaki cihazları bulur ve listeyi canlı tutar (bkz. PROTOCOL.md):
/// yayın + doğrudan duyuru, kapanırken "bye", sessiz kalanı TCP ile yoklama, yenilemede ağ taraması.
/// </summary>
public class Discovery
{
    readonly Settings st;
    readonly ConcurrentDictionary<string, Peer> peers = new();
    readonly ConcurrentDictionary<string, bool> probing = new();
    readonly CancellationTokenSource cts = new();
    static readonly IPAddress Group = IPAddress.Parse("239.255.71.100");
    UdpClient? udp;
    volatile bool scanning;

    public Discovery(Settings st) { this.st = st; }

    public List<Peer> Peers => peers.Values.OrderBy(p => p.Name, StringComparer.CurrentCultureIgnoreCase).ToList();
    public Peer? Get(string id) => peers.TryGetValue(id, out var p) ? p : null;
    public bool Scanning => scanning;

    public void Start()
    {
        udp = new UdpClient();
        udp.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
        try
        {
            // Windows'ta UDP "port ulaşılamaz" hatalarının dinlemeyi bozmasını engelle
            const int SIO_UDP_CONNRESET = -1744830452;
            udp.Client.IOControl(SIO_UDP_CONNRESET, new byte[] { 0 }, null);
        }
        catch { }
        udp.EnableBroadcast = true;
        udp.Client.Bind(new IPEndPoint(IPAddress.Any, Proto.UdpPort));
        foreach (var local in Interfaces().Select(x => x.Local).Distinct())
        {
            try { udp.JoinMulticastGroup(Group, local); } catch (SocketException) { }
        }
        _ = Task.Run(RxLoop);
        _ = Task.Run(TxLoop);
        _ = Task.Run(BrowseServices);
        // Son görülen cihazları hemen yokla
        foreach (var ip in st.LastIps.ToList()) _ = Probe(ip, 1500);
    }

    /// <summary>Kapanırken diğer cihazlara "çıkıyorum" der.</summary>
    public void Stop()
    {
        try
        {
            var bye = Encoding.UTF8.GetBytes(new JsonObject
            {
                ["app"] = Proto.App, ["v"] = 2, ["t"] = "bye", ["id"] = st.Id,
            }.ToJsonString());
            for (int k = 0; k < 2; k++)
            {
                foreach (var ep in Targets()) { try { udp?.Send(bye, bye.Length, ep); } catch { } }
                Thread.Sleep(60);
            }
        }
        catch { }
        cts.Cancel();
    }

    public void Upsert(Peer p)
    {
        bool isNew = !peers.ContainsKey(p.Id);
        if (isNew) Log.W($"Cihaz göründü: {p.Name} {p.Os} {p.Ip}");
        peers[p.Id] = p;
        st.RefreshTrustedName(p.Id, p.Name);
        if (isNew) st.RememberIp(p.Ip);
    }

    public JsonObject Hello() => new()
    {
        ["t"] = "hello", ["id"] = st.Id, ["name"] = st.Name,
        ["os"] = "windows", ["port"] = Proto.TcpPort,
    };

    byte[] Announce(bool reply) => Encoding.UTF8.GetBytes(new JsonObject
    {
        ["app"] = Proto.App,
        ["v"] = 2,
        ["t"] = "ann",
        ["id"] = st.Id,
        ["name"] = st.Name,
        ["os"] = "windows",
        ["port"] = Proto.TcpPort,
        ["reply"] = reply,
    }.ToJsonString());

    static IEnumerable<(IPAddress Local, IPAddress Bcast, string Desc)> Interfaces()
    {
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up || ni.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            IPInterfaceProperties props;
            try { props = ni.GetIPProperties(); } catch { continue; }
            foreach (var ua in props.UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var mask = ua.IPv4Mask;
                if (mask == null) continue;
                var ip = ua.Address.GetAddressBytes();
                var m = mask.GetAddressBytes();
                if (m.All(b => b == 0)) continue;
                var b = new byte[4];
                for (int i = 0; i < 4; i++) b[i] = (byte)(ip[i] | ~m[i]);
                yield return (ua.Address, new IPAddress(b), ni.Description ?? "");
            }
        }
    }

    public static List<string> Describe()
    {
        try { return Interfaces().Select(x => $"{x.Local}/{x.Bcast} ({x.Desc})").ToList(); }
        catch (Exception e) { return new List<string> { e.Message }; }
    }

    public static List<string> LocalIps()
    {
        try { return Interfaces().Where(x => !x.Desc.Contains("Wi-Fi Direct", StringComparison.OrdinalIgnoreCase)).Select(x => x.Local.ToString()).Distinct().ToList(); }
        catch { return new List<string>(); }
    }

    /// <summary>PC'nin kendi internetsiz ağının (Wi-Fi Direct) IP önekleri, ör. "192.168.137."</summary>
    public static List<string> HotspotPrefixes()
    {
        try
        {
            return Interfaces().Where(x => x.Desc.Contains("Wi-Fi Direct", StringComparison.OrdinalIgnoreCase))
                .Select(x => { var s = x.Local.ToString(); return s[..(s.LastIndexOf('.') + 1)]; }).Distinct().ToList();
        }
        catch { return new List<string>(); }
    }

    IEnumerable<IPEndPoint> Targets()
    {
        var list = new List<IPEndPoint> { new(IPAddress.Broadcast, Proto.UdpPort) };
        try { foreach (var x in Interfaces()) list.Add(new IPEndPoint(x.Bcast, Proto.UdpPort)); } catch { }
        foreach (var p in peers.Values)
            if (IPAddress.TryParse(p.Ip, out var a)) list.Add(new IPEndPoint(a, Proto.UdpPort));
        return list.DistinctBy(e => e.ToString());
    }

    async Task SendAnnounce()
    {
        var data = Announce(false);
        // Her ağ kartından ayrı yayın (Wi-Fi Direct ağı dahil)
        try
        {
            foreach (var (local, bcast, _) in Interfaces())
            {
                try
                {
                    using var s = new UdpClient(new IPEndPoint(local, 0)) { EnableBroadcast = true };
                    await s.SendAsync(data, data.Length, new IPEndPoint(bcast, Proto.UdpPort));
                    s.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface, local.GetAddressBytes());
                    await s.SendAsync(data, data.Length, new IPEndPoint(Group, Proto.UdpPort));
                }
                catch { }
            }
        }
        catch { }
        foreach (var ep in Targets())
        {
            try { await udp!.SendAsync(data, data.Length, ep); } catch { }
        }
    }

    async Task BrowseServices()
    {
        while (!cts.IsCancellationRequested)
        {
            try
            {
                var hosts = await Zeroconf.ZeroconfResolver.ResolveAsync("_hizliaktar._tcp.local.",
                    scanTime: TimeSpan.FromSeconds(2), cancellationToken: cts.Token);
                var ips = hosts.SelectMany(h => h.IPAddresses).Distinct()
                    .Where(ip => IPAddress.TryParse(ip, out var a) && a.AddressFamily == AddressFamily.InterNetwork);
                await Task.WhenAll(ips.Select(ip => Probe(ip, 1500)));
            }
            catch (OperationCanceledException) { return; }
            catch (Exception ex) { System.Diagnostics.Debug.WriteLine(ex); }
            try { await Task.Delay(peers.IsEmpty ? 4000 : 20000, cts.Token); }
            catch (OperationCanceledException) { return; }
        }
    }

    async Task TxLoop()
    {
        for (int i = 0; i < 3 && !cts.IsCancellationRequested; i++)
        {
            await SendAnnounce();
            try { await Task.Delay(400, cts.Token); } catch { return; }
        }
        while (!cts.IsCancellationRequested)
        {
            try
            {
                await SendAnnounce();
                CheckLiveness();
            }
            catch { }
            try { await Task.Delay(2000, cts.Token); } catch { break; }
        }
    }

    async Task RxLoop()
    {
        while (!cts.IsCancellationRequested)
        {
            try
            {
                var r = await udp!.ReceiveAsync(cts.Token);
                var j = JsonNode.Parse(Encoding.UTF8.GetString(r.Buffer)) as JsonObject;
                if (j == null || (string?)j["app"] != Proto.App) continue;
                var id = (string?)j["id"];
                if (string.IsNullOrEmpty(id) || id == st.Id) continue;
                if ((string?)j["t"] == "bye")
                {
                    peers.TryRemove(id, out _);
                    continue;
                }
                bool isNew = !peers.ContainsKey(id);
                Upsert(new Peer
                {
                    Id = id,
                    Name = (string?)j["name"] ?? "Cihaz",
                    Os = (string?)j["os"] ?? "?",
                    Ip = r.RemoteEndPoint.Address.ToString(),
                    Port = (int?)j["port"] ?? Proto.TcpPort,
                    LastSeen = DateTime.UtcNow,
                });
                if (isNew && !((bool?)j["reply"] ?? false))
                {
                    var d = Announce(true);
                    try { await udp.SendAsync(d, d.Length, new IPEndPoint(r.RemoteEndPoint.Address, Proto.UdpPort)); } catch { }
                }
            }
            catch (OperationCanceledException) { break; }
            catch { }
        }
    }

    /// <summary>6 sn'dir sesi çıkmayanı yokla; 12 sn'dir haber yoksa ve yoklama da cevapsızsa listeden çıkar.</summary>
    void CheckLiveness()
    {
        var now = DateTime.UtcNow;
        foreach (var p in peers.Values)
        {
            if ((now - p.LastSeen).TotalSeconds <= 6 || !probing.TryAdd(p.Id, true)) continue;
            _ = Task.Run(async () =>
            {
                try
                {
                    var alive = await Probe(p.Ip, 1500) != null;
                    if (!alive && peers.TryGetValue(p.Id, out var cur) && (DateTime.UtcNow - cur.LastSeen).TotalSeconds > 12)
                        peers.TryRemove(p.Id, out _);
                }
                finally { probing.TryRemove(p.Id, out _); }
            });
        }
    }

    /// <summary>Doğrudan IP'ye "merhaba" der, cevap verirse listeye ekler.</summary>
    public async Task<Peer?> Probe(string ip, int timeout = 3000)
    {
        try
        {
            using var c = new TcpClient();
            using (var t = new CancellationTokenSource(timeout)) await c.ConnectAsync(IPAddress.Parse(ip), Proto.TcpPort, t.Token);
            c.ReceiveTimeout = timeout;
            c.SendTimeout = timeout;
            var ns = c.GetStream();
            Proto.Write(ns, Hello());
            var j = Proto.Read(ns);
            if ((string?)j["t"] != "hello" || string.IsNullOrWhiteSpace((string?)j["id"])) return null;
            var p = new Peer
            {
                Id = (string)j["id"]!,
                Name = (string?)j["name"] ?? "Cihaz",
                Os = (string?)j["os"] ?? "?",
                Ip = ip,
                Port = (int?)j["port"] ?? Proto.TcpPort,
                LastSeen = DateTime.UtcNow,
            };
            if (p.Id != st.Id) Upsert(p);
            return p;
        }
        catch { return null; }
    }

    /// <summary>Yenile: hemen duyur, bilinenleri yokla, yerel ağları (/24) tara.</summary>
    public void Refresh()
    {
        if (scanning) return;
        scanning = true;
        _ = Task.Run(async () =>
        {
            try
            {
                for (int i = 0; i < 3; i++) { await SendAnnounce(); await Task.Delay(150); }
                var mine = new HashSet<string>();
                var targets = new List<string>(peers.Values.Select(p => p.Ip));
                foreach (var (local, _, _) in Interfaces())
                {
                    var s = local.ToString();
                    mine.Add(s);
                    var prefix = s[..(s.LastIndexOf('.') + 1)];
                    for (int i = 1; i < 255; i++) targets.Add(prefix + i);
                }
                var list = targets.Distinct().Where(t => !mine.Contains(t)).ToList();
                Log.W($"Ağ taraması: {list.Count} adres");
                using var gate = new SemaphoreSlim(64);
                await Task.WhenAll(list.Select(async ip =>
                {
                    await gate.WaitAsync();
                    try { await Probe(ip, 450); } finally { gate.Release(); }
                }));
            }
            catch { }
            finally { scanning = false; }
        });
    }
}
