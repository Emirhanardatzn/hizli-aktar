using System.ComponentModel;
using System.Diagnostics;
using System.IO.Pipes;
using System.Media;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;
using Microsoft.Win32;
using QRCoder;

namespace HizliAktar;

/// <summary>Ana pencere: içinde modern HTML arayüzü (WebView2) çalışır, tüm iş burada yapılır.</summary>
public class MainForm : Form
{
    readonly Settings st = Settings.Load();
    readonly TransferList transfers = new();
    readonly HistoryStore history = new();
    readonly Discovery disco;
    readonly TransferServer server;
    readonly HotspotManager hotspot = new();
    readonly NotifyIcon tray;
    WebView2? web;
    bool webFailed;
    readonly System.Windows.Forms.Timer uiTimer = new() { Interval = 400 };
    readonly List<PendingFile> pending = new();
    DateTime lastLanPhone = DateTime.UtcNow;
    DateTime hotspotChanged = DateTime.MinValue;
    readonly Dictionary<string, long> sizeCache = new();
    readonly Dictionary<int, (TaskCompletionSource<(bool, bool)> Tcs, JsonObject Payload)> offers = new();
    readonly bool startHidden;
    bool webReady;
    bool exiting;
    bool balloonOpensFolder;
    bool trayHintShown;
    bool startupOn;
    int offerSeq;
    string lastState = "";

    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    static readonly bool LightTheme = IsLightTheme();
    static readonly Color Bg = LightTheme ? Color.FromArgb(0xE7, 0xED, 0xF0) : Color.FromArgb(0x0F, 0x19, 0x20);

    static bool IsLightTheme()
    {
        try
        {
            using var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize");
            return k?.GetValue("AppsUseLightTheme") is not int v || v != 0;
        }
        catch { return true; }
    }

    [DllImport("psapi.dll")]
    static extern bool EmptyWorkingSet(IntPtr hProcess);

    [DllImport("dwmapi.dll")]
    static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int val, int size);

    public MainForm(string[] args)
    {
        Text = "HızlıAktar";
        Icon = Util.AppIcon();
        BackColor = Bg;
        AutoScaleMode = AutoScaleMode.Dpi;
        MinimumSize = new Size(980, 700);
        Size = new Size(1200, 800);
        StartPosition = FormStartPosition.CenterScreen;

        startHidden = args.Contains("--tray") && args.All(a => a.StartsWith("--"));
        if (startHidden)
        {
            WindowState = FormWindowState.Minimized;
            ShowInTaskbar = false;
        }


        disco = new Discovery(st);
        hotspot.PeerConnected += ip => _ = Task.Run(async () =>
        {
            for (int attempt = 0; attempt < 6; attempt++)
            {
                if (await disco.Probe(ip, 1500) != null) return;
                await Task.Delay(1000);
            }
        });
        server = new TransferServer(st, transfers, disco, AskAcceptAsync, (who, text) => { try { BeginInvoke(new Action(() => OnText(who, text))); } catch { } });

        tray = new NotifyIcon { Icon = Icon, Text = "HızlıAktar", Visible = true, ContextMenuStrip = BuildTrayMenu() };
        tray.DoubleClick += (_, _) => ShowMain();
        tray.BalloonTipClicked += (_, _) => { if (balloonOpensFolder) OpenFolder(); else ShowMain(); };

        transfers.Finished += t => { try { BeginInvoke(new Action(() => OnTransferFinished(t))); } catch { } };
        uiTimer.Tick += (_, _) => { PushState(false); AutoHotspot(); AutoScan(); };
        startupOn = IsStartup();

        AddPaths(args.Where(a => !a.StartsWith("--")));
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        try
        {
            int dark = LightTheme ? 0 : 1;
            DwmSetWindowAttribute(Handle, 20, ref dark, 4);                         // başlık çubuğu açık/koyu
            int caption = Bg.R | (Bg.G << 8) | (Bg.B << 16);                        // COLORREF (BGR)
            DwmSetWindowAttribute(Handle, 35, ref caption, 4);                      // Windows 11: başlık rengi zeminle aynı
            int border = caption;
            DwmSetWindowAttribute(Handle, 34, ref border, 4);
        }
        catch { }
    }

    ContextMenuStrip BuildTrayMenu()
    {
        var m = new ContextMenuStrip();
        m.Items.Add("HızlıAktar'ı aç", null, (_, _) => ShowMain());
        m.Items.Add("Gelen dosyalar klasörü", null, (_, _) => OpenFolder());
        m.Items.Add(new ToolStripSeparator());
        m.Items.Add("Çıkış", null, (_, _) => ExitApp());
        return m;
    }

    // ───────────────────────── Yaşam döngüsü ─────────────────────────

    protected override void OnLoad(EventArgs e)
    {
        base.OnLoad(e);
        if (!st.FirstRunDone)
        {
            st.FirstRunDone = true;
            st.Save();
            SetStartup(true);
        }
        else if (IsStartup()) SetStartup(true);   // exe taşındıysa ya da güncellendiyse başlangıç kaydı yeni dosyayı göstersin
        Log.W($"Başladı {Application.ProductVersion} | {Environment.ProcessPath} | ağlar: " +
              string.Join(", ", Discovery.Describe()));
        try { server.Start(); Log.W("TCP 47101 dinleniyor"); }
        catch (Exception ex)
        {
            Log.W("TCP 47101 açılamadı: " + ex.Message);
            MessageBox.Show(this, "Dosya alma portu (47101) açılamadı. Başka bir HızlıAktar açık olabilir.\n\n" + ex.Message,
                "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
        try { disco.Start(); Log.W("UDP 47100 dinleniyor"); } catch (Exception ex) { Log.W("UDP 47100 açılamadı: " + ex.Message); }
        hotspot.StatusChanged += x => Log.W("PC ağı: " + x);
        // İzin sorusu dinlemeyi bekletmesin: pencere açıldıktan sonra sor
        BeginInvoke(new Action(() => EnsureFirewall(false)));
        EnsureSendTo();
        StartPipeServer();
        if (!startHidden) CreateWeb();
        uiTimer.Start();
    }

    // Arayüz yalnızca pencere açıkken yaşar; tepsideyken kapatılır, bellek boşalır.
    void CreateWeb()
    {
        if (web != null || webFailed) return;
        web = new WebView2 { Dock = DockStyle.Fill, DefaultBackgroundColor = Bg };
        Controls.Add(web);
        InitWeb(web);
    }

    void DestroyWeb()
    {
        if (web == null) return;
        webReady = false;
        lastState = "";
        var w = web;
        web = null;
        Controls.Remove(w);
        try { w.Dispose(); } catch { }
        var t = new System.Windows.Forms.Timer { Interval = 2500 };
        t.Tick += (_, _) =>
        {
            t.Stop();
            t.Dispose();
            TrimMemory();
        };
        t.Start();
    }

    static void TrimMemory()
    {
        try
        {
            GC.Collect();
            GC.WaitForPendingFinalizers();
            GC.Collect();
            EmptyWorkingSet(Process.GetCurrentProcess().Handle);
        }
        catch { }
    }

    protected override void OnResize(EventArgs e)
    {
        base.OnResize(e);
        try
        {
            var cw = web?.CoreWebView2;
            if (cw != null)
                cw.MemoryUsageTargetLevel = WindowState == FormWindowState.Minimized
                    ? CoreWebView2MemoryUsageTargetLevel.Low
                    : CoreWebView2MemoryUsageTargetLevel.Normal;
        }
        catch { }
    }

    async void InitWeb(WebView2 web)
    {
        try
        {
            var udf = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "HizliAktar", "WebView2");
            var env = await CoreWebView2Environment.CreateAsync(null, udf);
            await web.EnsureCoreWebView2Async(env);
            var cw = web.CoreWebView2;
            cw.Settings.AreDefaultContextMenusEnabled = false;
            cw.Settings.AreDevToolsEnabled = false;
            cw.Settings.IsStatusBarEnabled = false;
            cw.Settings.IsZoomControlEnabled = false;
            cw.Settings.AreBrowserAcceleratorKeysEnabled = false;
            cw.NewWindowRequested += (_, a) => a.Handled = true;
            cw.WebMessageReceived += OnWebMessage;
            cw.NavigateToString(LoadUi());
        }
        catch (WebView2RuntimeNotFoundException)
        {
            webFailed = true;
            var r = MessageBox.Show(this,
                "Yeni arayüz için Microsoft Edge WebView2 gerekiyor (ücretsiz, Microsoft'un kendi bileşeni).\n\nİndirme sayfası açılsın mı?",
                "HızlıAktar", MessageBoxButtons.YesNo, MessageBoxIcon.Information);
            if (r == DialogResult.Yes)
                Process.Start(new ProcessStartInfo("https://go.microsoft.com/fwlink/p/?LinkId=2124703") { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            if (!ReferenceEquals(this.web, web)) return;   // pencere bu arada kapandı, sorun yok
            MessageBox.Show(this, "Arayüz açılamadı: " + ex.Message, "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
    }

    static string LoadUi()
    {
        using var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("HizliAktar.ui.html")!;
        using var r = new StreamReader(s);
        return r.ReadToEnd();
    }

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        if (startHidden)
        {
            Hide();
            WindowState = FormWindowState.Normal;
            ShowInTaskbar = true;
            TrimMemory();
        }
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!exiting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
            DestroyWeb();
            if (!trayHintShown)
            {
                trayHintShown = true;
                Balloon("HızlıAktar arka planda açık", "Dosya almaya devam ediyor. Kapatmak için sağ alttaki simgeye sağ tıkla → Çıkış.", false);
            }
            return;
        }
        base.OnFormClosing(e);
    }

    void ExitApp()
    {
        exiting = true;
        try { hotspot.Stop(); } catch { }
        try { disco.Stop(); } catch { }
        tray.Visible = false;
        tray.Dispose();
        Application.Exit();
    }

    void ShowMain()
    {
        CreateWeb();
        if (!Visible) Show();
        if (!ShowInTaskbar) ShowInTaskbar = true;
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        BringToFront();
        TopMost = true;
        TopMost = false;
    }

    // ───────────────────────── Arayüzle konuşma ─────────────────────────

    void Post(JsonObject o)
    {
        if (!webReady) return;
        try { web?.CoreWebView2?.PostWebMessageAsJson(o.ToJsonString()); } catch { }
    }

    void Toast(string text) => Post(new JsonObject { ["type"] = "toast", ["text"] = text });

    void OnWebMessage(object? sender, CoreWebView2WebMessageReceivedEventArgs e)
    {
        JsonObject? m;
        try { m = JsonNode.Parse(e.WebMessageAsJson) as JsonObject; } catch { return; }
        if (m == null) return;
        try
        {
            switch ((string?)m["cmd"])
            {
                case "ready":
                    webReady = true;
                    lastState = "";
                    foreach (var kv in offers) Post(kv.Value.Payload);   // arayüz yeniden açıldıysa bekleyen istekleri göster
                    break;
                case "pickFiles": PickFiles(); break;
                case "pickFolder": PickFolder(); break;
                case "drop":
                    var paths = new List<string>();
                    if (e.AdditionalObjects != null)
                        foreach (var o in e.AdditionalObjects)
                            if (o is CoreWebView2File f) paths.Add(f.Path);
                    AddPaths(paths);
                    break;
                case "removeFile":
                    var rp = (string?)m["path"] ?? "";
                    pending.RemoveAll(x => x.Full == rp);
                    break;
                case "cancel":
                    var ct = transfers.Get((int?)m["id"] ?? -1);
                    if (ct != null && !ct.Finished) _ = Task.Run(ct.Cancel);
                    break;
                case "refresh": disco.Refresh(); break;
                case "sendText":
                    var tids = (m["ids"] as JsonArray)?.Select(x => (string?)x ?? "").ToList() ?? new();
                    SendText((string?)m["text"] ?? "", tids);
                    break;
                case "clip":
                    var clip = "";
                    try { if (Clipboard.ContainsText()) clip = Clipboard.GetText(); } catch { }
                    Post(new JsonObject { ["type"] = "clip", ["text"] = clip.Length > 20000 ? clip[..20000] : clip });
                    break;
                case "clearFiles": pending.Clear(); break;
                case "send": SendTo((string?)m["id"] ?? ""); break;
                case "sendMany":
                    var ids = (m["ids"] as JsonArray)?.Select(x => (string?)x ?? "").ToList() ?? new();
                    SendMany(ids);
                    break;
                case "resend": if (long.TryParse((string?)m["id"], out var hid)) Resend(hid); break;
                case "openFile": OpenPath((string?)m["path"] ?? "", false); break;
                case "showFile": OpenPath((string?)m["path"] ?? "", true); break;
                case "clearHistory": history.Clear(); break;
                case "untrust": st.Untrust((string?)m["id"] ?? ""); break;
                case "addIp": _ = AddByIp((string?)m["ip"] ?? ""); break;
                case "offerReply":
                    if (offers.Remove((int?)m["id"] ?? -1, out var pend))
                        pend.Tcs.TrySetResult(((bool?)m["ok"] ?? false, (bool?)m["always"] ?? false));
                    break;
                case "hotspot": SetHotspot((bool?)m["on"] ?? false); break;
                case "qr": ShowQr(); break;
                case "openFolder": OpenFolder(); break;
                case "changeFolder": ChangeFolder(); break;
                case "firewall": EnsureFirewall(true); break;
                case "startup": SetStartup((bool?)m["on"] ?? false); break;
                case "rename":
                    var n = ((string?)m["name"])?.Trim();
                    if (!string.IsNullOrEmpty(n)) { st.Name = n; st.Save(); }
                    break;
                case "clearDone": transfers.RemoveFinished(); break;
            }
        }
        catch { }
        PushState(true);
    }

    void PushState(bool force)
    {
        if (!webReady) return;
        var json = BuildState().ToJsonString();
        if (!force && json == lastState) return;
        lastState = json;
        try { web?.CoreWebView2?.PostWebMessageAsJson(json); } catch { }
    }

    JsonObject BuildState()
    {
        long total = 0;
        var files = new JsonArray();
        foreach (var p in pending)
        {
            if (!sizeCache.TryGetValue(p.Full, out var len))
            {
                try { len = new FileInfo(p.Full).Length; } catch { len = 0; }
                sizeCache[p.Full] = len;
            }
            total += len;
            files.Add(new JsonObject { ["path"] = p.Full, ["name"] = p.Rel, ["size"] = len });
        }

        var peers = new JsonArray();
        foreach (var p in disco.Peers)
            peers.Add(new JsonObject { ["id"] = p.Id, ["name"] = p.Name, ["os"] = p.Os, ["ip"] = p.Ip, ["mine"] = st.IsTrusted(p.Id) });

        var trs = new JsonArray();
        foreach (var t in transfers.Snapshot())
        {
            trs.Add(new JsonObject
            {
                ["id"] = t.Id, ["incoming"] = t.Incoming, ["peer"] = t.Peer, ["count"] = t.Count,
                ["filesDone"] = t.FilesDone, ["current"] = t.Current, ["status"] = t.Status,
                ["finished"] = t.Finished, ["success"] = t.Success, ["error"] = t.Error,
                ["done"] = t.Done, ["total"] = t.Total, ["speed"] = Math.Round(t.Speed), ["percent"] = t.Percent,
                ["text"] = t.Text, ["code"] = t.Code,
            });
        }

        var hist = new JsonArray();
        foreach (var e in history.All().Take(150))
        {
            var hf = new JsonArray();
            foreach (var f in e.Files) hf.Add(new JsonObject { ["name"] = f.Name, ["size"] = f.Size, ["path"] = f.Path });
            hist.Add(new JsonObject
            {
                ["id"] = e.Id.ToString(), ["time"] = new DateTimeOffset(e.Time).ToUnixTimeMilliseconds(), ["incoming"] = e.Incoming,
                ["peer"] = e.Peer, ["success"] = e.Success, ["files"] = hf,
            });
        }

        var trusted = new JsonArray();
        foreach (var kv in st.TrustedList()) trusted.Add(new JsonObject { ["id"] = kv.Key, ["name"] = kv.Value });

        var ips = new JsonArray();
        foreach (var ip in Discovery.LocalIps()) ips.Add(ip);

        return new JsonObject
        {
            ["type"] = "state",
            ["me"] = new JsonObject { ["name"] = st.Name, ["folder"] = st.SaveFolder, ["ips"] = ips },
            ["files"] = files,
            ["total"] = total,
            ["peers"] = peers,
            ["scanning"] = disco.Scanning,
            ["transfers"] = trs,
            ["hotspot"] = new JsonObject
            {
                ["on"] = st.OfflineMode, ["running"] = hotspot.Running, ["status"] = hotspot.Status, ["phoneOnLan"] = PhoneOnLan(),
                ["ssid"] = hotspot.ActualSsid ?? st.ApSsid, ["pass"] = hotspot.ActualPass ?? st.ApPass,
            },
            ["startup"] = startupOn,
            ["history"] = hist,
            ["trusted"] = trusted,
        };
    }

    // ───────────────────────── Dosya seçimi ─────────────────────────

    void AddPaths(IEnumerable<string> paths)
    {
        foreach (var p in paths)
        {
            try
            {
                if (Directory.Exists(p))
                {
                    // Klasör yapısı korunur: "Tatil/Gün 1/foto.jpg"
                    var root = Path.GetDirectoryName(Path.TrimEndingDirectorySeparator(p)) ?? p;
                    foreach (var f in Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories))
                        if (!pending.Any(x => x.Full == f))
                            pending.Add(new PendingFile(f, Path.GetRelativePath(root, f).Replace('\\', '/')));
                }
                else if (File.Exists(p) && !pending.Any(x => x.Full == p)) pending.Add(new PendingFile(p, Path.GetFileName(p)));
            }
            catch { }
        }
        PushState(true);
    }

    void PickFiles()
    {
        using var d = new System.Windows.Forms.OpenFileDialog { Multiselect = true, Title = "Gönderilecek dosyaları seç" };
        if (d.ShowDialog(this) == DialogResult.OK) AddPaths(d.FileNames);
    }

    void PickFolder()
    {
        using var d = new FolderBrowserDialog { Description = "Gönderilecek klasörü seç (içindeki tüm dosyalar gider)", UseDescriptionForTitle = true };
        if (d.ShowDialog(this) == DialogResult.OK) AddPaths(new[] { d.SelectedPath });
    }

    // ───────────────────────── Gönderme ─────────────────────────

    void SendTo(string id) => SendMany(new List<string> { id });

    void SendMany(List<string> ids)
    {
        var targets = disco.Peers.Where(x => ids.Contains(x.Id)).ToList();
        if (targets.Count == 0) { Toast("Seçtiğin cihaz artık görünmüyor"); return; }
        if (pending.Count == 0) { Toast("Önce ne göndereceğini seç"); return; }
        var list = pending.ToList();
        pending.Clear();
        foreach (var p in targets)
            _ = Task.Run(() => TransferClient.Send(st, disco, p, list, null, transfers));
        Toast(targets.Count == 1 ? $"{targets[0].Name} cihazına gönderiliyor" : $"{targets.Count} cihaza gönderiliyor");
    }

    void SendText(string text, List<string> ids)
    {
        text = text.Trim();
        if (text.Length == 0) { Toast("Gönderilecek yazı boş"); return; }
        var targets = disco.Peers.Where(x => ids.Contains(x.Id)).ToList();
        if (targets.Count == 0) { Toast("Önce bir cihaz seç"); return; }
        foreach (var p in targets)
            _ = Task.Run(() => TransferClient.Send(st, disco, p, new List<PendingFile>(), text, transfers));
        Toast(Util.IsUrl(text) ? "Link gönderildi" : "Yazı gönderildi");
    }

    /// <summary>Telefondan gelen yazı: panoya kopyalanır; link ise tarayıcıda açılır.</summary>
    void OnText(string sender, string text)
    {
        try { Clipboard.SetText(text); } catch { }
        if (Util.IsUrl(text))
        {
            try { Process.Start(new ProcessStartInfo(text.Trim()) { UseShellExecute = true }); } catch { }
            Balloon($"{sender} bir link gönderdi", text.Length > 120 ? text[..120] + "…" : text, false);
        }
        else Balloon($"{sender} bir yazı gönderdi", "Panoya kopyalandı, Ctrl+V ile yapıştırabilirsin.", false);
    }

    DateTime started = DateTime.UtcNow, lastScan = DateTime.MinValue;

    /// <summary>Kimse görünmüyorsa ağı kendiliğinden tara: açılıştan 5 sn sonra, sonra 30 sn'de bir.</summary>
    void AutoScan()
    {
        var now = DateTime.UtcNow;
        if (disco.Peers.Count > 0 || disco.Scanning) return;
        if ((now - started).TotalSeconds < 5 || (now - lastScan).TotalSeconds < 30) return;
        lastScan = now;
        disco.Refresh();
    }

    /// <summary>Telefon aynı Wi-Fi'da görünüyor mu (PC'nin kendi ağı üzerinden değil)?</summary>
    bool PhoneOnLan()
    {
        var hp = Discovery.HotspotPrefixes();
        return disco.Peers.Any(p => p.Os == "android" && !hp.Any(x => p.Ip.StartsWith(x)));
    }

    /// <summary>
    /// İnternetsiz mod otomatik: telefon aynı Wi-Fi'dayken PC'nin kendi ağı kapalı kalır (Wi-Fi kartı
    /// iki ağa bölünüp yavaşlamasın); telefon görünmezse açılır.
    /// </summary>
    void AutoHotspot()
    {
        if (!st.OfflineMode)
        {
            if (hotspot.Running || hotspot.Status != "Kapalı") hotspot.Stop();
            return;
        }
        var now = DateTime.UtcNow;
        var hp = Discovery.HotspotPrefixes();
        bool onLan = PhoneOnLan();
        bool onHotspot = disco.Peers.Any(p => hp.Any(x => p.Ip.StartsWith(x)));
        bool busy = transfers.Snapshot().Any(t => !t.Finished);
        if (onLan) lastLanPhone = now;
        if ((now - hotspotChanged).TotalSeconds < 8 || busy) return;
        if (hotspot.Running && !hotspot.HasDirectClient && !onHotspot && onLan)
        {
            hotspot.Stop();
            hotspotChanged = now;
        }
        else if (!onLan && !hotspot.Running
                 && (now - lastLanPhone).TotalSeconds > 10 && !hotspot.Status.StartsWith("Açılamadı"))
        {
            hotspot.Start(st.ApSsid, st.ApPass);
            hotspotChanged = now;
        }
    }

    void Resend(long id)
    {
        var e = history.Get(id);
        if (e == null) return;
        var ok = e.Files.Where(f => File.Exists(f.Path)).Select(f => f.Path).ToList();
        if (ok.Count == 0) { Toast("Bu dosyalar artık bilgisayarda yok"); return; }
        pending.Clear();
        AddPaths(ok);
        Toast(ok.Count < e.Files.Count ? $"{ok.Count} dosya hazır, kalanlar silinmiş" : "Dosyalar hazır, cihaz seç");
    }

    void OpenPath(string path, bool inFolder)
    {
        try
        {
            if (!File.Exists(path)) { Toast("Dosya bulunamadı, taşınmış ya da silinmiş olabilir"); return; }
            if (inFolder) Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{path}\"") { UseShellExecute = true });
            else Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
        }
        catch { Toast("Dosya açılamadı"); }
    }

    async Task AddByIp(string ip)
    {
        ip = ip.Trim();
        if (ip.Length == 0) return;
        var p = await disco.Probe(ip);
        Toast(p != null ? $"Eklendi: {p.Name}" : $"{ip} adresinde HızlıAktar bulunamadı");
        PushState(true);
    }

    // ───────────────────────── Alma ─────────────────────────

    Task<(bool Ok, bool Always)> AskAcceptAsync(IncomingOffer o)
    {
        var tcs = new TaskCompletionSource<(bool, bool)>(TaskCreationOptions.RunContinuationsAsynchronously);
        try
        {
            BeginInvoke(new Action(() =>
            {
                ShowMain();
                SystemSounds.Asterisk.Play();
                if (webFailed)
                {
                    // Arayüz açılamıyorsa klasik pencereyle sor
                    var f = new AcceptForm(o);
                    f.FormClosed += (_, _) => tcs.TrySetResult((f.Accepted, f.Always));
                    f.Show();
                    f.Activate();
                    return;
                }
                int id = ++offerSeq;
                var files = new JsonArray();
                foreach (var f in o.Files.Take(40)) files.Add(new JsonObject { ["name"] = f.Name, ["size"] = f.Size });
                var payload = new JsonObject
                {
                    ["type"] = "offer", ["id"] = id, ["sender"] = o.SenderName,
                    ["count"] = o.Files.Count, ["total"] = o.Total, ["files"] = files,
                    ["text"] = o.Text, ["code"] = o.Code,
                };
                offers[id] = (tcs, payload);
                Post(payload);   // arayüz henüz açılıyorsa "ready" gelince gösterilir
                var timer = new System.Windows.Forms.Timer { Interval = 120_000 };
                timer.Tick += (_, _) =>
                {
                    timer.Stop();
                    timer.Dispose();
                    if (offers.Remove(id, out var t))
                    {
                        t.Tcs.TrySetResult((false, false));
                        Post(new JsonObject { ["type"] = "offerClose", ["id"] = id });
                    }
                };
                timer.Start();
            }));
        }
        catch { tcs.TrySetResult((false, false)); }
        return tcs.Task;
    }

    void OnTransferFinished(Transfer t)
    {
        history.Add(t);
        if (t.Count == 0)
        {
            if (!t.Success && !t.Incoming) Balloon("Yazı gönderilemedi", $"{t.Peer}: {t.Error}", false);
            PushState(true);
            return;
        }
        if (t.Success && t.Incoming)
            Balloon($"📥 {t.Count} dosya alındı", $"{t.Peer} · {Util.Size(t.Total)} · ort. {Util.Speed(t.Speed)}\nAçmak için tıkla.", true);
        else if (t.Success)
            Balloon($"📤 {t.Count} dosya gönderildi", $"{t.Peer} · {Util.Size(t.Total)} · ort. {Util.Speed(t.Speed)}", false);
        else
            Balloon(t.Incoming ? "Dosya alınamadı" : "Dosya gönderilemedi", $"{t.Peer}: {t.Error}", false);
        PushState(true);
    }

    void Balloon(string title, string text, bool opensFolder)
    {
        balloonOpensFolder = opensFolder;
        tray.ShowBalloonTip(5000, title, text, ToolTipIcon.Info);
    }

    // ───────────────────────── Ayarlar ─────────────────────────

    void SetHotspot(bool on)
    {
        st.OfflineMode = on;
        st.Save();
        hotspotChanged = DateTime.MinValue;
        lastLanPhone = DateTime.MinValue;
        if (!on) hotspot.Stop();
        AutoHotspot();
    }

    void ShowQr()
    {
        var addresses = new JsonArray();
        foreach (var ip in Discovery.LocalIps()) addresses.Add(ip);
        var payload = new JsonObject
        {
            ["ips"] = addresses,
            ["app"] = Proto.App, ["t"] = "pair", ["id"] = st.Id, ["name"] = st.Name,
            ["ssid"] = hotspot.ActualSsid ?? st.ApSsid, ["pass"] = hotspot.ActualPass ?? st.ApPass, ["key"] = st.PairKey,
        }.ToJsonString();
        using var gen = new QRCodeGenerator();
        using var data = gen.CreateQrCode(payload, QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(10);
        Post(new JsonObject
        {
            ["type"] = "qr",
            ["png"] = "data:image/png;base64," + Convert.ToBase64String(png),
            ["note"] = st.OfflineMode ? "Bir kere yeterli. Sonra telefonda \"Bağlan\" demen yeter."
                                      : "Not: İnternetsiz bağlantı için sağ alttan \"İnternetsiz mod\"u da aç.",
        });
    }

    void OpenFolder()
    {
        try
        {
            Directory.CreateDirectory(st.SaveFolder);
            Process.Start(new ProcessStartInfo("explorer.exe", $"\"{st.SaveFolder}\"") { UseShellExecute = true });
        }
        catch { }
    }

    void ChangeFolder()
    {
        using var d = new FolderBrowserDialog { Description = "Gelen dosyalar nereye kaydedilsin?", UseDescriptionForTitle = true, SelectedPath = st.SaveFolder };
        if (d.ShowDialog(this) == DialogResult.OK)
        {
            st.SaveFolder = d.SelectedPath;
            st.Save();
        }
    }

    static bool IsStartup()
    {
        try
        {
            using var k = Registry.CurrentUser.OpenSubKey(RunKey);
            return k?.GetValue("HizliAktar") != null;
        }
        catch { return false; }
    }

    void SetStartup(bool on)
    {
        try
        {
            using var k = Registry.CurrentUser.CreateSubKey(RunKey);
            if (on) k.SetValue("HizliAktar", $"\"{Environment.ProcessPath}\" --tray");
            else k.DeleteValue("HizliAktar", false);
        }
        catch { }
        startupOn = IsStartup();
    }

    /// <summary>Telefonun PC'yi görebilmesi için Windows Güvenlik Duvarı'na izin kuralı ekler.</summary>
    void EnsureFirewall(bool force)
    {
        var exe = Environment.ProcessPath ?? Application.ExecutablePath;
        if (!force && !Firewall.NeedsFix(exe, st.FirewallPortsDone)) return;
        if (!force)
        {
            // Pencere görünmüyorsa (tepside başladıysa) önce göster ki onay penceresi kaybolmasın
            if (!Visible) ShowMain();
            MessageBox.Show(this,
                "Telefonun bu bilgisayarı görebilmesi için Windows'un bir kerelik izni gerekiyor.\n\n" +
                "Birazdan çıkan pencerede \"Evet\"e bas. Bir daha sorulmayacak.",
                "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Information);
        }
        Log.W("Güvenlik duvarı izni isteniyor");
        if (Firewall.Fix(exe))
        {
            Log.W("Güvenlik duvarı kuralları kuruldu");
            st.FirewallPortsDone = true;
            st.Save();
            Toast("İzin verildi. Telefon artık bu bilgisayarı görebilir.");
            disco.Refresh();
        }
        else if (force) Toast("İzin verilmedi. Telefon bu bilgisayarı göremeyebilir.");
    }

    /// <summary>Dosya Gezgini'nde sağ tık → Gönder → "HızlıAktar" kısayolu.</summary>
    static void EnsureSendTo()
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (exe == null) return;
            var dir = Environment.GetFolderPath(Environment.SpecialFolder.SendTo);
            var lnkPath = Path.Combine(dir, "HızlıAktar.lnk");
            var t = Type.GetTypeFromProgID("WScript.Shell");
            if (t == null) return;
            dynamic sh = Activator.CreateInstance(t)!;
            dynamic lnk = sh.CreateShortcut(lnkPath);
            lnk.TargetPath = exe;
            lnk.IconLocation = exe + ",0";
            lnk.Description = "HızlıAktar ile telefona gönder";
            lnk.Save();
        }
        catch { }
    }

    /// <summary>İkinci kez açılırsa (ör. sağ tık → Gönder) dosyaları buraya alır.</summary>
    void StartPipeServer()
    {
        _ = Task.Run(async () =>
        {
            while (!exiting)
            {
                try
                {
                    using var srv = new NamedPipeServerStream(Program.PipeName, PipeDirection.In, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
                    await srv.WaitForConnectionAsync();
                    using var r = new StreamReader(srv);
                    var txt = await r.ReadToEndAsync();
                    var lines = txt.Split('\n', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
                    BeginInvoke(new Action(() =>
                    {
                        AddPaths(lines.Where(l => !l.StartsWith("--")));
                        ShowMain();
                    }));
                }
                catch { await Task.Delay(500); }
            }
        });
    }
}
