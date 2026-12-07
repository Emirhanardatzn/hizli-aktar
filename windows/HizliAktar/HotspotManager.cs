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
    public event Action<string>? PeerConnected;
    public bool HasDirectClient
    {
        get { lock (devices) return devices.Count != 0; }
    }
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
            // Public application marker only. Never advertise pairing keys or passwords.
            try
            {
                using var oui = new Windows.Storage.Streams.DataWriter();
                oui.WriteBytes(new byte[] { 0x02, 0x48, 0x41 });
                using var payload = new Windows.Storage.Streams.DataWriter();
                payload.WriteString("HizliAktar/1");
                p.Advertisement.InformationElements.Add(new WiFiDirectInformationElement
                    { Oui = oui.DetachBuffer(), OuiType = 1, Value = payload.DetachBuffer() });
            }
            catch (Exception ex) { System.Diagnostics.Debug.WriteLine(ex); }
            p.Advertisement.SupportedConfigurationMethods.Add(WiFiDirectConfigurationMethod.PushButton);
            p.Advertisement.LegacySettings.IsEnabled = true;
            p.Advertisement.LegacySettings.Ssid = ssid;
            p.Advertisement.LegacySettings.Passphrase = new PasswordCredential { Password = pass };
            p.StatusChanged += (s, e) =>
            {
                if (!ReferenceEquals(pub, p)) return;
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
            var ui = SynchronizationContext.Current ?? throw new InvalidOperationException("Pencere hazır değil.");
            var l = new WiFiDirectConnectionListener();
            l.ConnectionRequested += (_, args) =>
            {
                var request = args.GetConnectionRequest();
                ui.Post(async _ =>
                {
                    using (request)
                    {
                        if (!ReferenceEquals(pub, p)) return;
                        try
                        {
                            var dev = await WiFiDirectDevice.FromIdAsync(request.DeviceInformation.Id);
                            if (dev == null) { Set("Bağlantı isteği kabul edilemedi"); return; }
                            lock (devices)
                            {
                                if (!ReferenceEquals(pub, p)) { dev.Dispose(); return; }
                                devices.Add(dev);
                            }
                            dev.ConnectionStatusChanged += (device, change) =>
                            {
                                if (device.ConnectionStatus != WiFiDirectConnectionStatus.Disconnected) return;
                                lock (devices) { if (devices.Remove(device)) device.Dispose(); }
                            };
                            foreach (var ep in dev.GetConnectionEndpointPairs())
                                PeerConnected?.Invoke(ep.RemoteHostName.CanonicalName);
                        }
                        catch (Exception ex) { if (ReferenceEquals(pub, p)) Set("Bağlantı hatası: " + ex.Message); }
                    }
                }, null);
            };
            listener = l;

            ActualSsid = ssid;
            ActualPass = pass;
            pub = p;
            Set("Açılıyor…");
            p.Start();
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
