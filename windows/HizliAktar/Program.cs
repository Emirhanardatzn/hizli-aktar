using System.IO.Pipes;

namespace HizliAktar;

static class Program
{
    public const string PipeName = "HizliAktar_Pipe_v1";
    const string MutexName = "HizliAktar_SingleInstance_v1";

    [STAThread]
    static void Main(string[] args)
    {
        var mutex = new Mutex(true, MutexName, out bool first);
        if (!first)
        {
            if (CloseOlderInstances())
            {
                // Eski sürüm kapandı; kilidi devral ve yeni sürümle devam et
                try { first = mutex.WaitOne(8000); } catch (AbandonedMutexException) { first = true; }
            }
            if (!first)
            {
                // Aynı ya da daha yeni sürüm zaten açık: dosyaları (ya da "göster" isteğini) ona ilet.
                ForwardToRunning(args);
                return;
            }
        }
        GC.KeepAlive(mutex);

        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new MainForm(args));
    }

    static Version MyVersion() => Version.TryParse(Application.ProductVersion.Split('+')[0], out var v) ? v : new Version(0, 0);

    /// <summary>Arkada daha eski bir HızlıAktar çalışıyorsa kapatır (güncellemeden sonra eskisi açık kalmasın).</summary>
    static bool CloseOlderInstances()
    {
        bool closed = false;
        var me = Environment.ProcessId;
        var mine = MyVersion();
        foreach (var p in System.Diagnostics.Process.GetProcessesByName("HizliAktar"))
        {
            try
            {
                if (p.Id == me) continue;
                var path = p.MainModule?.FileName;
                Version other = new(0, 0);
                if (path != null)
                {
                    var fv = System.Diagnostics.FileVersionInfo.GetVersionInfo(path);
                    if (Version.TryParse((fv.ProductVersion ?? fv.FileVersion ?? "0.0").Split('+')[0], out var parsed)) other = parsed;
                }
                if (other < mine)
                {
                    p.Kill();
                    p.WaitForExit(5000);
                    closed = true;
                }
            }
            catch { }
            finally { p.Dispose(); }
        }
        return closed;
    }

    static void ForwardToRunning(string[] args)
    {
        try
        {
            using var c = new NamedPipeClientStream(".", PipeName, PipeDirection.Out);
            c.Connect(3000);
            using var w = new StreamWriter(c);
            w.Write(string.Join("\n", args.Length == 0 ? new[] { "--show" } : args));
            w.Flush();
        }
        catch { }
    }
}
