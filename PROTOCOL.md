# HızlıAktar protokolü (v2)

## Keşif — UDP 47100
JSON paketleri:
- `ann`: `{"app":"HizliAktar","v":2,"t":"ann","id","name","os","port","reply":bool}`
- `bye`: `{"app":"HizliAktar","v":2,"t":"bye","id"}` — kapanırken gönderilir, alan cihaz listeden hemen siler.

Kurallar:
- Ön planda 2 sn'de bir duyuru: tüm yayın adreslerine + bilinen her cihazın IP'sine (yayın engelli ağlar için).
- Arka planda (telefon, görünür mod) 10 sn'de bir.
- 6 sn'dir duyurusu gelmeyen cihaz TCP `hello` ile yoklanır; cevap verirse kalır. 12 sn'dir haber alınamayan silinir.
- Yenile: duyuru patlaması + bilinenleri yoklama + yerel /24 ağda 47101 portu taraması.

## Aktarım — TCP 47101
Çerçeve: `[u32 big-endian uzunluk][gövde]`.

### Düz (şifresiz) başlangıç
- `{"t":"hello"}` → `{"t":"hello","id","name","os","port"}` (yalnızca keşif yoklaması)
- İstemci: `{"t":"key","v":2,"id","name","os","pub":b64(P-256 SPKI),"n":b64(16 bayt),"psk":"bond"|"pair"|"none"}`
- Sunucu: `{"t":"key","v":2,"id","name","os","pub","n","psk":<anlaşılan>}`
  - `bond`: iki tarafta da karşı cihaz için saklı 32 baytlık bağ sırrı varsa.
  - `pair`: telefon PC'nin QR'ındaki `key`'i biliyorsa (PC kendi `PairKey`'ini kullanır).
  - aksi halde `none`.

### Anahtar türetme
```
Z     = ECDH(P-256) paylaşılan x koordinatı (32 bayt)
base  = SHA256("HizliAktar/v2" || Z || nİstemci || nSunucu || pskBaytları)
kC2S  = SHA256(base || "c2s"),  kS2C = SHA256(base || "s2c")
kod   = uint32_be(SHA256(base || "code")[0..4]) % 10000   (4 haneli doğrulama kodu)
```
pskBaytları: bond → 32 bayt, pair → UTF-8(PairKey), none → boş.

### Şifreli çerçeveler
AES-256-GCM, nonce = 4 sıfır bayt + 8 bayt sayaç (her yön 0'dan başlar), gövde = `şifreli || etiket(16)`.
Açık metnin ilk baytı tür: `J` (JSON kontrol) ya da `D` (dosya verisi, en fazla 1 MB).

### Akış
1. İ→S `J {"t":"offer","files":[{"p":"klasör/ad.jpg","s":boyut,"k":devamAnahtarı}],"text":"..."?}`
2. S→İ `J {"t":"accept","off":[her dosya için başlangıç baytı],"bond":b64?}` ya da `J {"t":"reject"}`
   - `bond` gelirse iki taraf birbirini "cihazım" olarak kaydeder.
3. Her dosya için İ→S `J {"t":"file","i":i}` ve ardından `off[i]`'den itibaren `D` çerçeveleri.
4. İ→S `J {"t":"end"}`, S→İ `J {"t":"done"}`.
- İptal: iptal eden taraf `J {"t":"cancel"}` gönderip bağlantıyı kapatır.
- Bağlantı koparsa gönderen 3 kez yeniden dener; alan taraf yarım dosyaları devam anahtarıyla bulup kaldığı yeri bildirir.
