# HızlıAktar

Android telefon ⇄ Windows PC arasında Quick Share / AirDrop gibi hızlı dosya aktarımı. İnternet gerekmez.

## Kurulum
1. **Releases → latest** sayfasından indir:
   - Telefona `HizliAktar.apk` (kurarken "bilinmeyen kaynaklara izin ver" de)
   - PC'ye `HizliAktar.exe` (kurulum yok, çift tıkla açılır)
2. PC'de ilk açılışta güvenlik duvarı izni sorar → **Evet**.
3. Telefonda uygulamayı aç, bildirim iznini ver.

## Kullanım
- **Telefon → PC:** Galeride Paylaş → HızlıAktar, ya da uygulamada "Foto / Video" / "Dosya" seç → listede PC'ye dokun.
- **PC → Telefon:** Dosyaları pencereye sürükle (ya da sağ tık → Gönder → HızlıAktar) → telefonu seç → Gönder.
- Gelen dosyalar: Telefonda `İndirilenler/HizliAktar`, PC'de `İndirilenler\HizliAktar`.

## İnternetsiz mod (Wi-Fi / internet yokken)
1. PC'de "PC kendi Wi-Fi ağını açsın" kutusunu işaretle.
2. Bir kerelik: PC'de "Telefonu eşleştir (QR)" → telefonda "PC ile eşleştir" ile QR'ı okut.
3. Sonra telefonda "İnternetsiz bağlan" → çıkan pencerede "Bağlan".

Yedek yol: Telefonun hotspot'unu aç (mobil veri kapalı olabilir), PC'yi ona bağla — normal modda çalışır.

## Teknik
- Keşif: UDP 47100 yayını; aktarım: TCP 47101, tek bağlantı, 1 MB parçalar.
- Android: Kotlin + Jetpack Compose (`android/`). Windows: C# .NET 8 WinForms, Wi-Fi Direct için WinRT (`windows/`).
- GitHub Actions her push'ta APK + EXE derleyip `latest` sürümüne koyar.
