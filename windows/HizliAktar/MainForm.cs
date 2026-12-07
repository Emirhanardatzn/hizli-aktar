using System.ComponentModel;
using System.Diagnostics;
using System.IO.Pipes;
using System.Media;
using System.Reflection;
using System.Text.Json.Nodes;
using Microsoft.Win32;

namespace HizliAktar;

public class MainForm : Form
{
    readonly Settings st = Settings.Load();
    readonly TransferList transfers = new();
    readonly Discovery disco;
    readonly TransferServer server;
    readonly HotspotManager hotspot = new();
    readonly NotifyIcon tray;
    readonly System.Windows.Forms.Timer uiTimer = new() { Interval = 400 };
    readonly List<string> pending = new();
    readonly Dictionary<int, ListViewItem> trItems = new();
    readonly bool startHidden;
    bool exiting;
    bool balloonOpensFolder;
    bool trayHintShown;
    string peerSig = "";

    // Kontroller
    Label lblTitle = null!, lblSub = null!, lblFilesInfo = null!, lblPeersHint = null!, lblHotspot = null!, lblActive = null!;
    ListView lvFiles = null!, lvPeers = null!, lvTransfers = null!;
    CheckBox chkOffline = null!, chkStartup = null!;
    ProgressBar pbActive = null!;

    const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";

    public MainForm(string[] args)
    {
        Text = "HızlıAktar";
        Icon = Util.AppIcon();
        Font = new Font("Segoe UI", 10f);
        AutoScaleMode = AutoScaleMode.Dpi;
        MinimumSize = new Size(900, 640);
        Size = new Size(1040, 760);
        StartPosition = FormStartPosition.CenterScreen;
        AllowDrop = true;

        startHidden = args.Contains("--tray") && args.All(a => a.StartsWith("--"));
        if (startHidden)
        {
            WindowState = FormWindowState.Minimized;
            ShowInTaskbar = false;
        }

        BuildUi();

        disco = new Discovery(st);
        server = new TransferServer(st, transfers, disco, AskAcceptAsync);

        tray = new NotifyIcon { Icon = Icon, Text = "HızlıAktar", Visible = true, ContextMenuStrip = BuildTrayMenu() };
        tray.DoubleClick += (_, _) => ShowMain();
        tray.BalloonTipClicked += (_, _) => { if (balloonOpensFolder) OpenFolder(); else ShowMain(); };

        transfers.Finished += t => { try { BeginInvoke(() => OnTransferFinished(t)); } catch { } };
        hotspot.StatusChanged += s => { try { BeginInvoke(new Action(UpdateHotspotLabel)); } catch { } };
        uiTimer.Tick += (_, _) => RefreshUi();

        DragEnter += OnDragEnter;
        DragDrop += OnDragDrop;

        AddPaths(args.Where(a => !a.StartsWith("--")));
    }

    // ───────────────────────── Arayüz ─────────────────────────

    void BuildUi()
    {
        var root = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 4, Padding = new Padding(12) };
        root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        root.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.Percent, 55));
        root.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        root.RowStyles.Add(new RowStyle(SizeType.Percent, 45));
        Controls.Add(root);

        // Başlık
        var header = new FlowLayoutPanel { FlowDirection = FlowDirection.TopDown, AutoSize = true, Dock = DockStyle.Fill, WrapContents = false };
        lblTitle = new Label { AutoSize = true, Font = new Font("Segoe UI", 16f, FontStyle.Bold), Cursor = Cursors.Hand };
        lblTitle.Click += (_, _) => RenamePc();
        lblSub = new Label { AutoSize = true, ForeColor = Color.DimGray };
        header.Controls.Add(lblTitle);
        header.Controls.Add(lblSub);
        root.Controls.Add(header, 0, 0);
        root.SetColumnSpan(header, 2);

        // Gönderilecek dosyalar
        var gFiles = new GroupBox { Text = "1) Gönderilecek dosyalar", Dock = DockStyle.Fill, Padding = new Padding(8) };
        var tFiles = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 3, ColumnCount = 1 };
        tFiles.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        tFiles.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        tFiles.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        lvFiles = MakeList(("Dosya", 300), ("Boyut", 100));
        lvFiles.AllowDrop = true;
        lvFiles.DragEnter += OnDragEnter;
        lvFiles.DragDrop += OnDragDrop;
        lvFiles.KeyDown += (_, e) => { if (e.KeyCode == Keys.Delete) RemoveSelectedFiles(); };
        var fb = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
        fb.Controls.Add(MakeButton("➕ Dosya ekle", (_, _) => PickFiles()));
        fb.Controls.Add(MakeButton("📁 Klasör ekle", (_, _) => PickFolder()));
        fb.Controls.Add(MakeButton("Seçileni çıkar", (_, _) => RemoveSelectedFiles()));
        fb.Controls.Add(MakeButton("Temizle", (_, _) => { pending.Clear(); RefreshFiles(); }));
        lblFilesInfo = new Label { AutoSize = true, ForeColor = Color.DimGray, Padding = new Padding(2, 4, 2, 2) };
        tFiles.Controls.Add(lvFiles, 0, 0);
        tFiles.Controls.Add(fb, 0, 1);
        tFiles.Controls.Add(lblFilesInfo, 0, 2);
        gFiles.Controls.Add(tFiles);
        root.Controls.Add(gFiles, 0, 1);

        // Yakındaki cihazlar
        var gPeers = new GroupBox { Text = "2) Yakındaki cihazlar", Dock = DockStyle.Fill, Padding = new Padding(8) };
        var tPeers = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 3, ColumnCount = 1 };
        tPeers.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        tPeers.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        tPeers.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        lvPeers = MakeList(("Cihaz", 240), ("Tür", 80), ("IP", 120));
        lvPeers.MultiSelect = false;
        lvPeers.DoubleClick += (_, _) => SendToSelected();
        var pb = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
        var btnSend = MakeButton("🚀 Seçili cihaza gönder", (_, _) => SendToSelected());
        btnSend.Font = new Font("Segoe UI", 11f, FontStyle.Bold);
        btnSend.Height = 42;
        pb.Controls.Add(btnSend);
        pb.Controls.Add(MakeButton("IP ile ekle", async (_, _) => await AddByIp()));
        lblPeersHint = new Label
        {
            AutoSize = true, ForeColor = Color.DimGray, Padding = new Padding(2, 4, 2, 2),
            Text = "Aranıyor… Telefonda HızlıAktar açık olmalı.",
        };
        tPeers.Controls.Add(lvPeers, 0, 0);
        tPeers.Controls.Add(pb, 0, 1);
        tPeers.Controls.Add(lblPeersHint, 0, 2);
        gPeers.Controls.Add(tPeers);
        root.Controls.Add(gPeers, 1, 1);

        // İnternetsiz mod + ayarlar
        var gOff = new GroupBox { Text = "📡 İnternetsiz mod ve ayarlar", Dock = DockStyle.Fill, AutoSize = true, Padding = new Padding(8) };
        var fo = new FlowLayoutPanel { Dock = DockStyle.Fill, AutoSize = true, FlowDirection = FlowDirection.LeftToRight };
        chkOffline = new CheckBox { Text = "PC kendi Wi-Fi ağını açsın (internet gerekmez)", AutoSize = true, Checked = st.OfflineMode, Margin = new Padding(3, 10, 12, 3) };
        chkOffline.CheckedChanged += (_, _) =>
        {
            st.OfflineMode = chkOffline.Checked;
            st.Save();
            if (chkOffline.Checked) hotspot.Start(st.ApSsid, st.ApPass); else hotspot.Stop();
        };
        lblHotspot = new Label { AutoSize = true, Text = "Durum: Kapalı", ForeColor = Color.DarkSlateBlue, Margin = new Padding(3, 11, 16, 3) };
        fo.Controls.Add(chkOffline);
        fo.Controls.Add(lblHotspot);
        fo.SetFlowBreak(lblHotspot, true);
        fo.Controls.Add(MakeButton("📱 Telefonu eşleştir (QR)", (_, _) => ShowPairQr()));
        fo.Controls.Add(MakeButton("📂 Gelen dosyalar klasörü", (_, _) => OpenFolder()));
        fo.Controls.Add(MakeButton("Klasörü değiştir", (_, _) => ChangeFolder()));
        fo.Controls.Add(MakeButton("Güvenlik duvarı izni", (_, _) => EnsureFirewall(true)));
        chkStartup = new CheckBox { Text = "Windows açılınca başlat", AutoSize = true, Checked = IsStartup(), Margin = new Padding(12, 10, 3, 3) };
        chkStartup.CheckedChanged += (_, _) => SetStartup(chkStartup.Checked);
        fo.Controls.Add(chkStartup);
        gOff.Controls.Add(fo);
        root.Controls.Add(gOff, 0, 2);
        root.SetColumnSpan(gOff, 2);

        // Aktarımlar
        var gTr = new GroupBox { Text = "Aktarımlar", Dock = DockStyle.Fill, Padding = new Padding(8) };
        var tTr = new TableLayoutPanel { Dock = DockStyle.Fill, RowCount = 3, ColumnCount = 1 };
        tTr.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        tTr.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        tTr.RowStyles.Add(new RowStyle(SizeType.AutoSize));
        var activeRow = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, AutoSize = true };
        activeRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 60));
        activeRow.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 40));
        pbActive = new ProgressBar { Dock = DockStyle.Fill, Height = 22, Maximum = 100 };
        lblActive = new Label { AutoSize = true, Text = "Aktif aktarım yok", Margin = new Padding(8, 3, 3, 3) };
        activeRow.Controls.Add(pbActive, 0, 0);
        activeRow.Controls.Add(lblActive, 1, 0);
        lvTransfers = MakeList(("Yön", 90), ("Cihaz", 150), ("Dosya", 240), ("İlerleme", 170), ("Hız", 100), ("Durum", 200));
        var tb = new FlowLayoutPanel { AutoSize = true, Dock = DockStyle.Fill };
        tb.Controls.Add(MakeButton("Bitenleri temizle", (_, _) => ClearFinished()));
        tTr.Controls.Add(activeRow, 0, 0);
        tTr.Controls.Add(lvTransfers, 0, 1);
        tTr.Controls.Add(tb, 0, 2);
        gTr.Controls.Add(tTr);
        root.Controls.Add(gTr, 0, 3);
        root.SetColumnSpan(gTr, 2);

        UpdateHeader();
        RefreshFiles();
    }

    static ListView MakeList(params (string Title, int Width)[] cols)
    {
        var lv = new ListView
        {
            View = View.Details, FullRowSelect = true, HideSelection = false, Dock = DockStyle.Fill, GridLines = false,
        };
        foreach (var (t, w) in cols) lv.Columns.Add(t, w);
        typeof(ListView).GetProperty("DoubleBuffered", BindingFlags.NonPublic | BindingFlags.Instance)?.SetValue(lv, true);
        return lv;
    }

    static Button MakeButton(string text, EventHandler onClick)
    {
        var b = new Button { Text = text, AutoSize = true, Height = 36, Padding = new Padding(6, 2, 6, 2) };
        b.Click += onClick;
        return b;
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

    void UpdateHeader()
    {
        lblTitle.Text = $"HızlıAktar — {st.Name}  ✎";
        var ips = Discovery.LocalIps();
        lblSub.Text = $"Gelen dosyalar: {st.SaveFolder}" + (ips.Count > 0 ? $"     IP: {string.Join(", ", ips)}" : "");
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
            chkStartup.Checked = true;
        }
        EnsureFirewall(false);
        try { server.Start(); }
        catch (Exception ex)
        {
            MessageBox.Show(this, "Dosya alma portu (47101) açılamadı. Başka bir HızlıAktar açık olabilir.\n\n" + ex.Message,
                "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Warning);
        }
        try { disco.Start(); } catch { }
        if (st.OfflineMode) hotspot.Start(st.ApSsid, st.ApPass);
        EnsureSendTo();
        StartPipeServer();
        uiTimer.Start();
    }

    protected override void OnShown(EventArgs e)
    {
        base.OnShown(e);
        if (startHidden)
        {
            Hide();
            WindowState = FormWindowState.Normal;
            ShowInTaskbar = true;
        }
    }

    protected override void OnFormClosing(FormClosingEventArgs e)
    {
        if (!exiting && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            Hide();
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
        if (!Visible) Show();
        if (!ShowInTaskbar) ShowInTaskbar = true;
        if (WindowState == FormWindowState.Minimized) WindowState = FormWindowState.Normal;
        Activate();
        BringToFront();
        TopMost = true;
        TopMost = false;
    }

    // ───────────────────────── Dosya seçimi ─────────────────────────

    void OnDragEnter(object? s, DragEventArgs e)
    {
        if (e.Data?.GetDataPresent(DataFormats.FileDrop) == true) e.Effect = DragDropEffects.Copy;
    }

    void OnDragDrop(object? s, DragEventArgs e)
    {
        if (e.Data?.GetData(DataFormats.FileDrop) is string[] paths) AddPaths(paths);
    }

    void AddPaths(IEnumerable<string> paths)
    {
        foreach (var p in paths)
        {
            try
            {
                if (Directory.Exists(p))
                {
                    foreach (var f in Directory.EnumerateFiles(p, "*", SearchOption.AllDirectories))
                        if (!pending.Contains(f)) pending.Add(f);
                }
                else if (File.Exists(p) && !pending.Contains(p)) pending.Add(p);
            }
            catch { }
        }
        RefreshFiles();
    }

    void PickFiles()
    {
        using var d = new OpenFileDialog { Multiselect = true, Title = "Gönderilecek dosyaları seç" };
        if (d.ShowDialog(this) == DialogResult.OK) AddPaths(d.FileNames);
    }

    void PickFolder()
    {
        using var d = new FolderBrowserDialog { Description = "Gönderilecek klasörü seç (içindeki tüm dosyalar gider)", UseDescriptionForTitle = true };
        if (d.ShowDialog(this) == DialogResult.OK) AddPaths(new[] { d.SelectedPath });
    }

    void RemoveSelectedFiles()
    {
        foreach (ListViewItem it in lvFiles.SelectedItems) pending.Remove((string)it.Tag!);
        RefreshFiles();
    }

    void RefreshFiles()
    {
        lvFiles.BeginUpdate();
        lvFiles.Items.Clear();
        long total = 0;
        foreach (var p in pending)
        {
            long len = 0;
            try { len = new FileInfo(p).Length; } catch { }
            total += len;
            lvFiles.Items.Add(new ListViewItem(new[] { Path.GetFileName(p), Util.Size(len) }) { Tag = p, ToolTipText = p });
        }
        lvFiles.EndUpdate();
        lblFilesInfo.Text = pending.Count == 0
            ? "Dosyaları buraya sürükleyip bırakabilirsin. Gezginde sağ tık → Gönder → HızlıAktar da olur."
            : $"{pending.Count} dosya · {Util.Size(total)}";
    }

    // ───────────────────────── Gönderme ─────────────────────────

    Peer? SelectedPeer() => lvPeers.SelectedItems.Count > 0 ? lvPeers.SelectedItems[0].Tag as Peer : null;

    void SendToSelected()
    {
        var p = SelectedPeer();
        if (p == null)
        {
            MessageBox.Show(this, "Önce sağdaki listeden bir cihaz seç.", "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }
        if (pending.Count == 0)
        {
            MessageBox.Show(this, "Önce göndermek istediğin dosyaları ekle (ya da pencereye sürükle).", "HızlıAktar", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }
        var list = pending.ToList();
        pending.Clear();
        RefreshFiles();
        _ = Task.Run(() => TransferClient.Send(st, p, list, transfers));
    }

    async Task AddByIp()
    {
        using var f = new PromptForm("IP ile cihaz ekle", "Telefon uygulamasındaki cihaz listesinin altında IP yazar. O adresi gir:");
        if (f.ShowDialog(this) != DialogResult.OK || f.Value.Length == 0) return;
        var p = await disco.Probe(f.Value);
        MessageBox.Show(this, p != null ? $"Eklendi: {p.Name}" : $"{f.Value} adresinde HızlıAktar bulunamadı.", "HızlıAktar");
        peerSig = "";
    }

    // ───────────────────────── Alma ─────────────────────────

    Task<(bool Ok, bool Always)> AskAcceptAsync(IncomingOffer o)
    {
        var tcs = new TaskCompletionSource<(bool, bool)>(TaskCreationOptions.RunContinuationsAsynchronously);
        try
        {
            BeginInvoke(() =>
            {
                SystemSounds.Asterisk.Play();
                var f = new AcceptForm(o);
                f.FormClosed += (_, _) => tcs.TrySetResult((f.Accepted, f.Always));
                f.Show();
                f.Activate();
            });
        }
        catch { tcs.TrySetResult((false, false)); }
        return tcs.Task;
    }

    void OnTransferFinished(Transfer t)
    {
        if (t.Success && t.Incoming)
            Balloon($"📥 {t.Count} dosya alındı", $"{t.Peer} · {Util.Size(t.Total)} · ort. {Util.Speed(t.Speed)}\nAçmak için tıkla.", true);
        else if (t.Success)
            Balloon($"📤 {t.Count} dosya gönderildi", $"{t.Peer} · {Util.Size(t.Total)} · ort. {Util.Speed(t.Speed)}", false);
        else
            Balloon(t.Incoming ? "Dosya alınamadı" : "Dosya gönderilemedi", $"{t.Peer}: {t.Error}", false);
    }

    void Balloon(string title, string text, bool opensFolder)
    {
        balloonOpensFolder = opensFolder;
        tray.ShowBalloonTip(5000, title, text, ToolTipIcon.Info);
    }

    // ───────────────────────── Ekran yenileme ─────────────────────────

    void RefreshUi()
    {
        RefreshPeers();
        RefreshTransfers();
    }

    void RefreshPeers()
    {
        var ps = disco.Peers;
        var sig = string.Join("|", ps.Select(p => p.Id + p.Name + p.Ip));
        if (sig == peerSig) return;
        peerSig = sig;
        var sel = SelectedPeer()?.Id;
        lvPeers.BeginUpdate();
        lvPeers.Items.Clear();
        foreach (var p in ps)
        {
            var it = new ListViewItem(new[]
            {
                (p.Os == "windows" ? "💻 " : "📱 ") + p.Name,
                p.Os == "android" ? "Telefon" : "PC",
                p.Ip,
            }) { Tag = p };
            lvPeers.Items.Add(it);
            if (p.Id == sel) it.Selected = true;
        }
        if (lvPeers.SelectedItems.Count == 0 && lvPeers.Items.Count == 1) lvPeers.Items[0].Selected = true;
        lvPeers.EndUpdate();
        lblPeersHint.Text = ps.Count == 0
            ? "Aranıyor… Telefonda HızlıAktar açık ve aynı Wi-Fi'da (ya da internetsiz modda) olmalı."
            : "Cihaza çift tıkla ya da seçip \"Gönder\"e bas.";
    }

    void RefreshTransfers()
    {
        var all = transfers.Snapshot();
        foreach (var t in all)
        {
            if (!trItems.TryGetValue(t.Id, out var it))
            {
                it = new ListViewItem(Enumerable.Repeat("", 6).ToArray()) { Tag = t };
                trItems[t.Id] = it;
                lvTransfers.Items.Insert(0, it);
            }
            Set(it, 0, t.Incoming ? "↓ Gelen" : "↑ Giden");
            Set(it, 1, t.Peer);
            Set(it, 2, t.Finished ? $"{t.Count} dosya" : $"{Math.Min(t.FilesDone + 1, t.Count)}/{t.Count} · {t.Current}");
            Set(it, 3, $"%{t.Percent} · {Util.Size(t.Done)} / {Util.Size(t.Total)}");
            Set(it, 4, t.Done > 0 ? Util.Speed(t.Speed) : "");
            Set(it, 5, t.Finished ? (t.Success ? "✓ Tamamlandı" : "✗ " + t.Error) : (t.Status ?? "Aktarılıyor…"));
            var color = t.Finished ? (t.Success ? Color.DarkGreen : Color.Firebrick) : SystemColors.WindowText;
            if (it.ForeColor != color) it.ForeColor = color;
        }

        var active = all.Where(t => !t.Finished).ToList();
        if (active.Count == 0)
        {
            pbActive.Value = 0;
            lblActive.Text = "Aktif aktarım yok";
        }
        else
        {
            long total = active.Sum(t => t.Total), done = active.Sum(t => t.Done);
            int pct = total > 0 ? (int)Math.Min(100, done * 100 / total) : 0;
            pbActive.Value = pct;
            lblActive.Text = $"%{pct} · {Util.Speed(active.Sum(t => t.Speed))}";
        }
    }

    static void Set(ListViewItem it, int i, string text)
    {
        if (it.SubItems[i].Text != text) it.SubItems[i].Text = text;
    }

    void ClearFinished()
    {
        foreach (var id in transfers.RemoveFinished())
        {
            if (trItems.Remove(id, out var it)) lvTransfers.Items.Remove(it);
        }
    }

    // ───────────────────────── Ayarlar ─────────────────────────

    void UpdateHotspotLabel()
    {
        lblHotspot.Text = "Durum: " + hotspot.Status +
            (hotspot.Running ? $"    Ağ adı: {hotspot.ActualSsid}    Şifre: {hotspot.ActualPass}" : "");
    }


    void RenamePc()
    {
        using var f = new PromptForm("PC adı", "Telefonda bu PC hangi isimle görünsün?", st.Name);
        if (f.ShowDialog(this) == DialogResult.OK && f.Value.Length > 0)
        {
            st.Name = f.Value;
            st.Save();
            UpdateHeader();
        }
    }

    void ShowPairQr()
    {
        var payload = new JsonObject
        {
            ["app"] = Proto.App, ["t"] = "pair", ["id"] = st.Id, ["name"] = st.Name,
            ["ssid"] = hotspot.Running ? hotspot.ActualSsid ?? st.ApSsid : st.ApSsid, ["pass"] = hotspot.Running ? hotspot.ActualPass ?? st.ApPass : st.ApPass, ["key"] = st.PairKey,
        }.ToJsonString();
        using var f = new QrForm(payload, hotspot.Running ? hotspot.ActualSsid ?? st.ApSsid : st.ApSsid);
        f.ShowDialog(this);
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
            UpdateHeader();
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

    static void SetStartup(bool on)
    {
        try
        {
            using var k = Registry.CurrentUser.CreateSubKey(RunKey);
            if (on) k.SetValue("HizliAktar", $"\"{Environment.ProcessPath}\" --tray");
            else k.DeleteValue("HizliAktar", false);
        }
        catch { }
    }

    /// <summary>Telefonun PC'yi görebilmesi için Windows Güvenlik Duvarı'na izin kuralı ekler.</summary>
    void EnsureFirewall(bool force)
    {
        var exe = Environment.ProcessPath ?? Application.ExecutablePath;
        if (!force && st.FirewallExe == exe) return;
        if (!force)
        {
            var r = MessageBox.Show(this,
                "Telefonun bu PC'yi bulabilmesi için Windows Güvenlik Duvarı'nda izin vermek gerekiyor.\n\n" +
                "Şimdi izin verilsin mi? (Yönetici onayı penceresi çıkacak, \"Evet\" de.)",
                "HızlıAktar — ilk kurulum", MessageBoxButtons.YesNo, MessageBoxIcon.Question);
            if (r != DialogResult.Yes)
            {
                st.FirewallExe = exe;
                st.Save();
                return;
            }
        }
        try
        {
            var psi = new ProcessStartInfo("cmd.exe",
                "/c netsh advfirewall firewall delete rule name=HizliAktar & " +
                $"netsh advfirewall firewall add rule name=HizliAktar dir=in action=allow program=\"{exe}\" enable=yes profile=any")
            {
                Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden,
            };
            using var p = Process.Start(psi);
            p?.WaitForExit(20000);
            st.FirewallExe = exe;
            st.Save();
            if (force) MessageBox.Show(this, "Güvenlik duvarı izni verildi.", "HızlıAktar");
        }
        catch (Win32Exception)
        {
            // kullanıcı yönetici onayını iptal etti
        }
        catch { }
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
                    BeginInvoke(() =>
                    {
                        AddPaths(lines.Where(l => !l.StartsWith("--")));
                        ShowMain();
                    });
                }
                catch { await Task.Delay(500); }
            }
        });
    }
}
