using System.ComponentModel;
using System.Diagnostics;

namespace HizliAktar;

/// <summary>
/// Windows Güvenlik Duvarı: izin, exe'nin yerine değil bağlantı noktalarına verilir (exe taşınınca bozulmaz).
/// Windows'un daha önce bu exe için koyduğu "engelle" kuralları da silinir (engel kuralı izinden önce gelir).
/// </summary>
public static class Firewall
{
    const string TcpRule = "HizliAktar TCP";
    const string UdpRule = "HizliAktar UDP";

    /// <summary>Kurallar eksik mi ya da bu exe için engel kuralı var mı? (Yönetici gerekmez.)</summary>
    public static bool NeedsFix(string exe, bool doneBefore)
    {
        try
        {
            var t = Type.GetTypeFromProgID("HNetCfg.FwPolicy2");
            if (t == null) return !doneBefore;
            dynamic pol = Activator.CreateInstance(t)!;
            bool tcp = false, udp = false, block = false;
            foreach (dynamic r in pol.Rules)
            {
                try
                {
                    if (!(bool)r.Enabled || (int)r.Direction != 1) continue;   // 1 = gelen
                    string name = (string?)r.Name ?? "";
                    int action = (int)r.Action;                                // 0 = engelle, 1 = izin ver
                    string app = (string?)r.ApplicationName ?? "";
                    if (action == 0 && app.Length > 0)
                    {
                        var full = Environment.ExpandEnvironmentVariables(app);
                        if (string.Equals(full, exe, StringComparison.OrdinalIgnoreCase)) block = true;
                    }
                    if (action == 1 && name == TcpRule) tcp = true;
                    if (action == 1 && name == UdpRule) udp = true;
                }
                catch { }
            }
            return block || !tcp || !udp;
        }
        catch
        {
            return !doneBefore;
        }
    }

    /// <summary>Kuralları kurar (tek bir yönetici onayı ister).</summary>
    public static bool Fix(string exe)
    {
        var cmd = "/c " + string.Join(" & ", new[]
        {
            $"netsh advfirewall firewall delete rule name=all program=\"{exe}\"",
            "netsh advfirewall firewall delete rule name=HizliAktar",
            $"netsh advfirewall firewall delete rule name=\"{TcpRule}\"",
            $"netsh advfirewall firewall delete rule name=\"{UdpRule}\"",
            $"netsh advfirewall firewall add rule name=\"{TcpRule}\" dir=in action=allow protocol=TCP localport=47101-47102 profile=any",
            $"netsh advfirewall firewall add rule name=\"{UdpRule}\" dir=in action=allow protocol=UDP localport=47100 profile=any",
            $"netsh advfirewall firewall add rule name=HizliAktar dir=in action=allow program=\"{exe}\" profile=any",
        });
        try
        {
            using var p = Process.Start(new ProcessStartInfo("cmd.exe", cmd)
            {
                Verb = "runas", UseShellExecute = true, WindowStyle = ProcessWindowStyle.Hidden,
            });
            p?.WaitForExit(30000);
            return true;
        }
        catch (Win32Exception)
        {
            return false;   // yönetici onayı verilmedi
        }
        catch
        {
            return false;
        }
    }
}
