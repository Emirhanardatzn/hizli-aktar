using System.Collections.Concurrent;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Text.Json.Nodes;

namespace HizliAktar;

/// <summary>Yakındaki cihazları UDP yayınıyla bulur.</summary>
public class Discovery
{
    readonly Settings st;
    readonly ConcurrentDictionary<string, Peer> peers = new();
    readonly CancellationTokenSource cts = new();
    UdpClient? udp;

    public Discovery(Settings st) { this.st = st; }

    public List<Peer> Peers => peers.Values.OrderBy(p => p.Name, StringComparer.CurrentCultureIgnoreCase).ToList();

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
        _ = Task.Run(RxLoop);
        _ = Task.Run(TxLoop);
    }

    public void Stop() => cts.Cancel();

    public void Upsert(Peer p) => peers[p.Id] = p;

    byte[] Announce(bool reply) => Encoding.UTF8.GetBytes(new JsonObject
    {
        ["app"] = Proto.App,
        ["t"] = "ann",
        ["id"] = st.Id,
        ["name"] = st.Name,
        ["os"] = "windows",
        ["port"] = Proto.TcpPort,
        ["reply"] = reply,
    }.ToJsonString());

    static IEnumerable<(IPAddress Local, IPAddress Bcast)> Broadcasts()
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
                yield return (ua.Address, new IPAddress(b));
            }
        }
    }

    public static List<string> LocalIps()
    {
        try { return Broadcasts().Select(x => x.Local.ToString()).Distinct().ToList(); }
        catch { return new List<string>(); }
    }

    async Task TxLoop()
    {
        while (!cts.IsCancellationRequested)
        {
            try
            {
                var data = Announce(false);
                foreach (var (local, bcast) in Broadcasts())
                {
                    try
                    {
                        using var s = new UdpClient(new IPEndPoint(local, 0)) { EnableBroadcast = true };
                        await s.SendAsync(data, data.Length, new IPEndPoint(bcast, Proto.UdpPort));
                    }
                    catch { }
                }
                try { await udp!.SendAsync(data, data.Length, new IPEndPoint(IPAddress.Broadcast, Proto.UdpPort)); } catch { }
                Prune();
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
                bool isNew = !peers.ContainsKey(id);
                peers[id] = new Peer
                {
                    Id = id,
                    Name = (string?)j["name"] ?? "Cihaz",
                    Os = (string?)j["os"] ?? "?",
                    Ip = r.RemoteEndPoint.Address.ToString(),
                    Port = (int?)j["port"] ?? Proto.TcpPort,
                    LastSeen = DateTime.UtcNow,
                };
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

    void Prune()
    {
        var now = DateTime.UtcNow;
        foreach (var kv in peers)
        {
            if (!kv.Value.Sticky && (now - kv.Value.LastSeen).TotalSeconds > 25) peers.TryRemove(kv.Key, out _);
        }
    }

    /// <summary>Doğrudan IP'ye "merhaba" der, cevap verirse listeye ekler.</summary>
    public async Task<Peer?> Probe(string ip)
    {
        try
        {
            using var c = new TcpClient();
            using (var t = new CancellationTokenSource(3000)) await c.ConnectAsync(ip, Proto.TcpPort, t.Token);
            c.ReceiveTimeout = 3000;
            var ns = c.GetStream();
            Proto.Write(ns, new JsonObject { ["t"] = "hello" });
            var j = Proto.Read(ns);
            var p = new Peer
            {
                Id = (string)j["id"]!,
                Name = (string?)j["name"] ?? "Cihaz",
                Os = (string?)j["os"] ?? "?",
                Ip = ip,
                Port = (int?)j["port"] ?? Proto.TcpPort,
                Sticky = true,
            };
            if (p.Id != st.Id) Upsert(p);
            return p;
        }
        catch { return null; }
    }
}
