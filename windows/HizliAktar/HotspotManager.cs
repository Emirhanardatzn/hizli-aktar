using Windows.Devices.WiFiDirect;
using Windows.Security.Credentials;

namespace HizliAktar;

/// <summary>
/// İnternetsiz mod: PC'nin Wi-Fi kartıyla kendi küçük Wi-Fi ağını (Wi-Fi Direct) açar.
/// Telefon bu ağa bağlanır, internet hiç gerekmez.
/// </summary>
public class HotspotManager
{
    WiFiDirectAdvertisementPublisher? pub;
    WiFiDirectConnectionListener? listener;
    readonly List<WiFiDirectDevice> devices = new();
    public event Action<string>? StatusChanged;
    public string Status { get; private set; } = "Kapalı";
    public bool Running { get; private set; }
    public string? ActualSsid { get; private set; }
    public string? ActualPass { get; private set; }

    public void Start(string ssid, string pass)
    {
        Stop();
        try
        {
            var p = new WiFiDirectAdvertisementPublisher();
            p.Advertisement.IsAutonomousGroupOwnerEnabled = true;
            p.Advertisement.ListenStateDiscoverability = WiFiDirectAdvertisementListenStateDiscoverability.Normal;
            p.Advertisement.LegacySettings.IsEnabled = true;
            p.Advertisement.LegacySettings.Ssid = ssid;
            p.Advertisement.LegacySettings.Passphrase = new PasswordCredential { Password = pass };
            p.StatusChanged += (s, e) =>
            {
                switch (e.Status)
                {
                    case WiFiDirectAdvertisementPublisherStatus.Started:
                        Running = true;
                        try
                        {
                            ActualSsid = s.Advertisement.LegacySettings.Ssid;
                            ActualPass = s.Advertisement.LegacySettings.Passphrase?.Password ?? pass;
                        }
                        catch { ActualSsid = ssid; ActualPass = pass; }
                        Set("Açık ✓");
                        break;
                    case WiFiDirectAdvertisementPublisherStatus.Aborted:
                        Running = false;
                        Set("Açılamadı: " + ErrText(e.Error));
                        break;
                    case WiFiDirectAdvertisementPublisherStatus.Stopped:
                        Running = false;
                        Set("Kapalı");
                        break;
                    default:
                        Set(e.Status.ToString());
                        break;
                }
            };

            // Bağlanmak isteyen cihazları otomatik kabul et
            var l = new WiFiDirectConnectionListener();
            l.ConnectionRequested += async (_, e) =>
            {
                try
                {
                    var req = e.GetConnectionRequest();
                    var dev = await WiFiDirectDevice.FromIdAsync(req.DeviceInformation.Id);
                    if (dev != null) lock (devices) devices.Add(dev);
                }
                catch { }
            };
            listener = l;

            ActualSsid = ssid;
            ActualPass = pass;
            p.Start();
            pub = p;
            Set("Açılıyor…");
        }
        catch (Exception ex)
        {
            Set("Açılamadı: " + ex.Message);
        }
    }

    static string ErrText(WiFiDirectError e) => e switch
    {
        WiFiDirectError.RadioNotAvailable => "Wi-Fi kapalı ya da kart Wi-Fi Direct desteklemiyor",
        WiFiDirectError.ResourceInUse => "Wi-Fi kartı meşgul (Windows 'Mobil etkin nokta' açıksa kapat)",
        _ => e.ToString(),
    };

    public void Stop()
    {
        if (pub != null)
        {
            try { pub.Stop(); } catch { }
            pub = null;
        }
        listener = null;
        lock (devices)
        {
            foreach (var d in devices) try { d.Dispose(); } catch { }
            devices.Clear();
        }
        Running = false;
        Set("Kapalı");
    }

    void Set(string s)
    {
        Status = s;
        StatusChanged?.Invoke(s);
    }
}
