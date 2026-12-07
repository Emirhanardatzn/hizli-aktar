using QRCoder;

namespace HizliAktar;

/// <summary>"X dosya göndermek istiyor — kabul?" penceresi.</summary>
public class AcceptForm : Form
{
    public bool Accepted { get; private set; }
    public bool Always => chkAlways.Checked;
    readonly CheckBox chkAlways;
    readonly System.Windows.Forms.Timer timer = new() { Interval = 1000 };
    int left = 115;

    public AcceptForm(IncomingOffer o)
    {
        Text = "HızlıAktar — gelen dosya";
        Icon = Util.AppIcon();
        Font = new Font("Segoe UI", 10f);
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false; MinimizeBox = false;
        StartPosition = FormStartPosition.CenterScreen;
        TopMost = true;
        ShowInTaskbar = true;
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(460, 330);

        var title = new Label
        {
            Text = $"📥 {o.SenderName} sana {o.Files.Count} dosya göndermek istiyor ({Util.Size(o.Total)})",
            Font = new Font("Segoe UI", 11f, FontStyle.Bold),
            Location = new Point(16, 14), Size = new Size(428, 48),
        };
        var lb = new ListBox { Location = new Point(16, 66), Size = new Size(428, 150), IntegralHeight = false };
        foreach (var f in o.Files) lb.Items.Add($"{f.Name}   ({Util.Size(f.Size)})");
        chkAlways = new CheckBox { Text = "Bu cihazdan hep otomatik kabul et", Location = new Point(16, 226), AutoSize = true };
        var btnYes = new Button { Text = "Kabul et", Location = new Point(228, 270), Size = new Size(104, 40) };
        var btnNo = new Button { Text = "Reddet", Location = new Point(340, 270), Size = new Size(104, 40) };
        var lblTime = new Label { Location = new Point(16, 280), AutoSize = true, ForeColor = Color.Gray };
        btnYes.Click += (_, _) => { Accepted = true; Close(); };
        btnNo.Click += (_, _) => { Accepted = false; Close(); };
        timer.Tick += (_, _) =>
        {
            left--;
            lblTime.Text = $"{left} sn içinde otomatik reddedilir";
            if (left <= 0) { Accepted = false; Close(); }
        };
        timer.Start();
        Controls.AddRange(new Control[] { title, lb, chkAlways, btnYes, btnNo, lblTime });
        AcceptButton = btnYes;
        FormClosed += (_, _) => timer.Stop();
    }
}

/// <summary>Telefonla eşleştirme QR kodu.</summary>
public class QrForm : Form
{
    public QrForm(string payload, string ssid)
    {
        Text = "Telefonu eşleştir";
        Icon = Util.AppIcon();
        Font = new Font("Segoe UI", 10f);
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false; MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent;
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(420, 520);

        using var gen = new QRCodeGenerator();
        using var data = gen.CreateQrCode(payload, QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(8);
        Image img;
        using (var ms = new MemoryStream(png))
        using (var tmp = Image.FromStream(ms))
            img = new Bitmap(tmp);

        var pic = new PictureBox
        {
            Image = img, SizeMode = PictureBoxSizeMode.Zoom,
            Location = new Point(35, 14), Size = new Size(350, 350), BackColor = Color.White,
        };
        var lbl = new Label
        {
            Text = "Telefonda HızlıAktar'ı aç → \"PC ile eşleştir (QR okut)\" → bu kodu okut.\n\n" +
                   "Bir kere yapman yeterli. Sonra internet yokken de telefon bu PC'nin ağına (" + ssid + ") kendisi bağlanır.",
            Location = new Point(16, 372), Size = new Size(388, 96),
        };
        var ok = new Button { Text = "Tamam", Location = new Point(300, 470), Size = new Size(104, 38), DialogResult = DialogResult.OK };
        Controls.AddRange(new Control[] { pic, lbl, ok });
        AcceptButton = ok;
    }
}

/// <summary>Basit metin sorma penceresi.</summary>
public class PromptForm : Form
{
    readonly TextBox tb;
    public string Value => tb.Text.Trim();

    public PromptForm(string title, string label, string initial = "")
    {
        Text = title;
        Icon = Util.AppIcon();
        Font = new Font("Segoe UI", 10f);
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false; MinimizeBox = false;
        StartPosition = FormStartPosition.CenterParent;
        AutoScaleMode = AutoScaleMode.Dpi;
        ClientSize = new Size(380, 150);
        var lbl = new Label { Text = label, Location = new Point(14, 12), Size = new Size(352, 40) };
        tb = new TextBox { Text = initial, Location = new Point(14, 56), Size = new Size(352, 28) };
        var ok = new Button { Text = "Tamam", Location = new Point(176, 100), Size = new Size(92, 36), DialogResult = DialogResult.OK };
        var cancel = new Button { Text = "Vazgeç", Location = new Point(274, 100), Size = new Size(92, 36), DialogResult = DialogResult.Cancel };
        Controls.AddRange(new Control[] { lbl, tb, ok, cancel });
        AcceptButton = ok; CancelButton = cancel;
    }
}
