using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace HizliAktar;

/// <summary>Uçtan uca şifreleme: P-256 ECDH ile anahtar, AES-256-GCM ile veri (bkz. PROTOCOL.md).</summary>
public static class Crypto
{
    public static byte[] Random(int n) => RandomNumberGenerator.GetBytes(n);

    public record Keys(byte[] C2S, byte[] S2C, string Code);

    static byte[] Cat(params byte[][] parts)
    {
        var r = new byte[parts.Sum(p => p.Length)];
        int o = 0;
        foreach (var p in parts) { Buffer.BlockCopy(p, 0, r, o, p.Length); o += p.Length; }
        return r;
    }

    public static Keys Derive(ECDiffieHellman mine, byte[] peerSpki, byte[] nClient, byte[] nServer, byte[] psk)
    {
        using var peer = ECDiffieHellman.Create();
        peer.ImportSubjectPublicKeyInfo(peerSpki, out _);
        // SHA256("HizliAktar/v2" || Z || nC || nS || psk)
        var b = mine.DeriveKeyFromHash(peer.PublicKey, HashAlgorithmName.SHA256,
            Encoding.ASCII.GetBytes("HizliAktar/v2"), Cat(nClient, nServer, psk));
        var c = SHA256.HashData(Cat(b, "code"u8.ToArray()));
        uint num = BinaryPrimitives.ReadUInt32BigEndian(c) % 10000;
        return new Keys(SHA256.HashData(Cat(b, "c2s"u8.ToArray())), SHA256.HashData(Cat(b, "s2c"u8.ToArray())), num.ToString("D4"));
    }

    public static string Hex(byte[] b, int n) => Convert.ToHexString(b, 0, n).ToLowerInvariant();
}

/// <summary>Şifreli çift yönlü kanal: [u32 uzunluk][AES-GCM(tür + veri) || etiket].</summary>
public sealed class SecureChannel : IDisposable
{
    public const byte J = (byte)'J';
    public const byte D = (byte)'D';

    readonly Stream inp, outp;
    readonly AesGcm tx, rx;
    long txc, rxc;
    readonly object txLock = new();

    public SecureChannel(Stream inp, Stream outp, byte[] txKey, byte[] rxKey)
    {
        this.inp = inp;
        this.outp = outp;
        tx = new AesGcm(txKey, 16);
        rx = new AesGcm(rxKey, 16);
    }

    static byte[] Nonce(long c)
    {
        var n = new byte[12];
        BinaryPrimitives.WriteInt64BigEndian(n.AsSpan(4), c);
        return n;
    }

    public void Send(byte type, byte[] data, int off, int len)
    {
        lock (txLock)
        {
            var plain = new byte[len + 1];
            plain[0] = type;
            Buffer.BlockCopy(data, off, plain, 1, len);
            var frame = new byte[4 + plain.Length + 16];
            BinaryPrimitives.WriteInt32BigEndian(frame, plain.Length + 16);
            tx.Encrypt(Nonce(txc++), plain, frame.AsSpan(4, plain.Length), frame.AsSpan(4 + plain.Length, 16));
            outp.Write(frame, 0, frame.Length);
        }
    }

    public void SendJson(JsonObject o)
    {
        var b = Encoding.UTF8.GetBytes(o.ToJsonString());
        lock (txLock)
        {
            Send(J, b, 0, b.Length);
            outp.Flush();
        }
    }

    public (byte Type, byte[] Buf, int Off, int Len) Recv()
    {
        var head = new byte[4];
        inp.ReadExactly(head, 0, 4);
        int len = BinaryPrimitives.ReadInt32BigEndian(head);
        if (len < 17 || len > (2 << 20)) throw new IOException("Geçersiz çerçeve");
        var buf = new byte[len];
        inp.ReadExactly(buf, 0, len);
        var plain = new byte[len - 16];
        try
        {
            rx.Decrypt(Nonce(rxc++), buf.AsSpan(0, len - 16), buf.AsSpan(len - 16, 16), plain);
        }
        catch (CryptographicException)
        {
            throw new IOException("Güvenlik doğrulaması başarısız");
        }
        return (plain[0], plain, 1, plain.Length - 1);
    }

    public JsonObject RecvJson()
    {
        var f = Recv();
        if (f.Type != J) throw new IOException("Beklenmeyen veri");
        return JsonNode.Parse(Encoding.UTF8.GetString(f.Buf, f.Off, f.Len))!.AsObject();
    }

    public void Dispose()
    {
        tx.Dispose();
        rx.Dispose();
    }
}
