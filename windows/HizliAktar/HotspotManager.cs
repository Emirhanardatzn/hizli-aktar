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
    public event Action<string>? StatusChanged;
    public string Status { get; private set; } = "Kapalı";

    public void Start(string ssid, string pass)
    {
        Stop();
        try
        {
            var p = new WiFiDirectAdvertisementPublisher();
            p.Advertisement.IsAutonomousGroupOwnerEnabled = true;
            p.Advertisement.LegacySettings.IsEnabled = true;
            p.Advertisement.LegacySettings.Ssid = ssid;
            var cred = new PasswordCredential { Password = pass };
            p.Advertisement.LegacySettings.Passphrase = cred;
            p.StatusChanged += (s, e) =>
            {
                var txt = e.Status switch
                {
                    WiFiDirectAdvertisementPublisherStatus.Started => "Açık ✓ (ağ adı: " + ssid + ")",
                    WiFiDirectAdvertisementPublisherStatus.Stopped => "Kapalı",
                    WiFiDirectAdvertisementPublisherStatus.Aborted => "Açılamadı: " + ErrText(e.Error),
                    _ => e.Status.ToString(),
                };
                Set(txt);
            };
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
        WiFiDirectError.RadioNotAvailable => "Wi-Fi kapalı ya da kart desteklemiyor",
        WiFiDirectError.ResourceInUse => "Wi-Fi kartı meşgul (mobil etkin nokta açıksa kapat)",
        _ => e.ToString(),
    };

    public void Stop()
    {
        if (pub != null)
        {
            try { pub.Stop(); } catch { }
            pub = null;
        }
        Set("Kapalı");
    }

    void Set(string s)
    {
        Status = s;
        StatusChanged?.Invoke(s);
    }
}
