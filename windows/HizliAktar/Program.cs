using System.IO.Pipes;

namespace HizliAktar;

static class Program
{
    public const string PipeName = "HizliAktar_Pipe_v1";
    const string MutexName = "HizliAktar_SingleInstance_v1";

    [STAThread]
    static void Main(string[] args)
    {
        using var mutex = new Mutex(true, MutexName, out bool first);
        if (!first)
        {
            // Uygulama zaten açık: dosyaları (ya da "göster" isteğini) açık olana ilet.
            ForwardToRunning(args);
            return;
        }

        Application.SetHighDpiMode(HighDpiMode.PerMonitorV2);
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);
        Application.Run(new MainForm(args));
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
