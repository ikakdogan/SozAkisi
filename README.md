# Söz Akışı

Spotify, YouTube Music veya YouTube'da çalan şarkının sözlerini İngilizce + Türkçe olarak akıtır, kilit ekranında da gösterir.
Kelimeye dokununca Türkçesi, okunuşu (IPA) ve sesli telaffuzu çıkar; kelime **Kelime Havuzu**na eklenir.

## APK nasıl çıkarılır (GitHub ile, bilgisayara program kurmadan)

1. github.com'da ücretsiz hesap açın ve giriş yapın.
2. Sağ üstteki **+** → **New repository**. İsim: `SozAkisi`. **Private** seçebilirsiniz. **Create repository**.
3. Açılan sayfada **uploading an existing file** bağlantısına tıklayın.
4. Bu zip'i bilgisayarda açın. `SozAkisi` klasörünün **içindeki her şeyi** (`.github` klasörü dahil) sayfaya sürükleyin → **Commit changes**.
   - `.github` klasörü görünmüyorsa: Windows'ta Gezgin → Görünüm → Gizli öğeler.
5. Üstteki **Actions** sekmesine geçin. "APK Olustur" çalışmaya başlar (yaklaşık 3–5 dk).
   Başlamadıysa: **APK Olustur** → **Run workflow**.
6. Yeşil tik çıkınca o çalışmaya tıklayın → en altta **Artifacts** → **SozAkisi-APK** indirin.
   Zip'in içinden `app-debug.apk` çıkar.

Alternatif: Android Studio → **Open** → bu klasör → **Build → Build APK(s)**.

## Telefona kurulum

1. APK'yı telefona atın (WhatsApp'ta kendinize, Drive, kablo…) ve açın.
2. "Bilinmeyen kaynaklar" uyarısı çıkarsa o uygulamaya izin verin.
3. Uygulamayı açın:
   - **1. Bildirim erişimi** → İzin ver. Söz Akışı gri/kilitliyse: **Uygulama bilgisini aç** → sağ üst **⋮** → **Kısıtlı ayarlara izin ver**, sonra tekrar deneyin.
   - **2. Diğer uygulamaların üzerinde göster** (isteğe bağlı) → ekranı yakınca sözler kendiliğinden açılır.
4. Spotify'da İngilizce bir şarkı açın → **Sözleri aç**.
   İlk seferde Türkçe çeviri modeli (~30 MB) iner, internet gerekir.

## Söz ekranındaki düğmeler

- **EN+TR / EN / TR**: hangi dilin akacağı.
- **−½ / +½**: sözler şarkının önünde ya da gerisinde kalırsa yarım saniye kaydırır.
- **Ekran: açık / normal**: söz ekranındayken ekranın kapanmasını engeller.
- **Havuz**: kelime havuzu. Dokun: dinle, uzun bas: sil, **Dışa aktar**: CSV olarak paylaş.

## Bilinmesi gerekenler

- Sözler ücretsiz LRCLIB veritabanından gelir. Popüler şarkıların çoğunda zamanlı söz var, bazılarında yok.
- Satır çevirileri telefondaki Google çeviri modeliyle yapılır. Anlamı verir ama şiirsel olmayabilir.
- Okunuş ve İngilizce tanım dictionaryapi.dev'den gelir. Sesli okuma telefonun kendi seslendirme motoruyla yapılır.
- "Ekran açılınca kendiliğinden açılma" bazı telefonlarda (özellikle Android 14–15, Xiaomi/Samsung pil ayarları) çalışmayabilir.
  En garantili yöntem: söz ekranı açıkken telefonu kilitleyin. Ekranı tekrar yaktığınızda sözler kilit ekranında görünür.
