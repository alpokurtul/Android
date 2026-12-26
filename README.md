# Ada Paneli

Android'de ekranın üstünde duran, iPhone'un Dinamik Ada'sına benzer bir panel.
Dokununca dalgalanarak açılır, bir okyanus gibi kabarır. Müzik kontrolü, sürükleyerek kapatma
ve ön kamerayla göz temasında açılma özellikleri vardır.

## Özellikler

- **Kapalı hal:** Varsayılan olarak görünmez. Müzik çalarken ortada, sesle oynayan küçük bir ekolayzır belirir (Spotify gibi uygulamalarda da). Zamanlayıcı çalışıyorsa sağda kalan süre (mavi) görünür, solda ekolayzır varsa o da kalır. Fener açıksa süreden solda turuncu nokta belirir. Ekranın üst ortasına dokununca ada anında genişleyerek saati ve kontrolleri gösterir, 8 saniye sonra yeniden gizlenir.
- **Dokun, aç:** Ada yay gibi büyür, alttan dalgalı bir okyanus yükselir. Tekrar dokununca kapanır.
- **Sürükleyerek kapatma:** Adayı yukarı çek (ya da hızlı yukarı savur), kaybolur. Bırakırsan yerine geri döner.
  Ada şu durumlarda yeniden gelir: yeni parça başlarsa, şarj takılırsa, zamanlayıcı bitince, göz temasıyla ya da "Paneli başlat" düğmesiyle.
- **Müzik kontrolü:** Spotify gibi medya oynatıcıların parçasını gösterir (kapak, başlık, sanatçı, süre ve kalan süre).
  Önceki, 10 saniye geri, oynat/duraklat, 10 saniye ileri ve sonraki düğmeleri vardır. İlerleme çubuğuna dokunarak konum seçilir.
  Yeni parça başlayınca "Şimdi çalıyor" olayı çıkar.
- **Göz temasıyla açılış (isteğe bağlı):** Ön kamera, iki gözün de açık olduğunu ve başın kameraya döndüğünü görürse paneli açar.
- **Şarj olayı:** Şarj kablosu takılınca ada kısa süre açılır, pil yüzdesini gösterir.
- **Zamanlayıcı:** 5 dakika. Süre aktıkça okyanus yükselir, süre dolunca titreşir.
- **Düşük RAM'li telefonlar:** Okyanusun ikinci dalga katmanı ve sürekli animasyon kapatılır. Ada yine çalışır.

## Gereksinimler

- Android 8.0 (API 26) ve üzeri
- "Diğer uygulamaların üzerinde göster" izni (uygulama ilk açılışta sorar)
- Müzik kontrolü için **bildirim erişimi** (Ayarlar'dan verilir)
- Göz temasıyla açılış için **kamera** izni ve ön kamera
- Fener için kamera donanımında flaş

### Android 13 ve üzeri: "Kısıtlı ayar"

APK'yı dosya yöneticisiyle kurduysan Android bildirim erişimini ilk seferde engelleyebilir ve
"Bu ayar kısıtlandı" uyarısı çıkar. Bu durumda:

1. **Ayarlar → Uygulamalar → Ada Paneli** sayfasını aç.
2. Sağ üstteki **⋮** menüsünden **Kısıtlı ayarlara izin ver**'i seç.
3. Uygulamaya dön ve **Müzik erişimini ver**'e tekrar bas.

## APK'yı indirip kurmak

1. Repodaki **Actions** sekmesine gir, **APK derle** çalışmasını aç.
2. Yeşil işaretli son çalışmanın altındaki **ada-paneli-apk** artifact'ini indir.
3. İndirilen zip'i aç, içindeki `app-debug.apk` dosyasına dokun.
4. Dosya yöneticisine veya tarayıcıya "Bilinmeyen uygulamaları yükle" izni ver.
5. Uygulamayı aç. Sırayla: overlay izni, bildirim erişimi (gerekirse kısıtlı ayar), göz temasını istersen kamera izni.

## Eski sürümün üstüne kurulamıyorsa

Her build'in imzası aynı olmalıdır. İmza anahtarı secret'ları tanımlı değilse
her CI çalışması farklı bir geçici anahtarla imzalar ve Android güncellemeyi reddeder.
Bu durumda eski sürümü bir kez kaldır, sonra yeni APK'yı kur.

## Kalıcı imza anahtarı kurulumu (bir kez)

Bu adım yapılınca bundan sonraki tüm sürümler eski sürümün üstüne kurulabilir.

1. Anahtarı oluştur (bilgisayarında, Java yüklüyse):

   ```bash
   keytool -genkeypair -v -keystore ada-paneli.jks -alias ada \
     -keyalg RSA -keysize 2048 -validity 10000
   ```

2. Dosyayı Base64'e çevir:

   ```bash
   base64 -w0 ada-paneli.jks > ada-paneli.jks.b64
   ```

3. Reponun **Settings → Secrets and variables → Actions** bölümüne şu dört secret'ı ekle:

   | Secret adı          | Değer                                     |
   |---------------------|-------------------------------------------|
   | `KEYSTORE_B64`      | `ada-paneli.jks.b64` dosyasının içeriği   |
   | `KEYSTORE_PASSWORD` | Keytool'da girdiğin keystore şifresi      |
   | `KEY_ALIAS`         | `ada`                                     |
   | `KEY_PASSWORD`      | Anahtarın şifresi                         |

4. `ada-paneli.jks` ve `.b64` dosyalarını güvenli bir yere yedekle.
   Kaybedersen aynı imzayla bir daha güncelleme yapamazsın. Bu dosyalar repoya girmez (`.gitignore` engeller).

## Göz temasıyla açılış hakkında

- Yöntem: ML Kit yüz algılama. İki gözün açıklığı ve baş yönü (sağa-sola, yukarı-aşağı) ölçülür.
  İki göz de açık ve baş ±12° içindeyse "kameraya bakıyor" sayılır ve 0,6 saniye sürerse panel açılır.
- Bu bir **bakış yönü (iris) ölçümü değildir**. Başını kameraya çevirip gözlerin açık olduğunda tetiklenir.
  Gerçek göz takibi için daha ağır bir model (MediaPipe) gerekir; bu sürümde yoktur.
- Ön kamera yalnızca **Göz temasında aç** düğmesiyle açılır ve bildirim görünür kaldığı sürece çalışır.
  Bildirimdeki **Durdur** ile kapatılır. Kamera sürekli çalıştığı için pil tüketir.

## Yerelde derlemek

Android Studio ile repo klasörünü aç, **Run** tuşuna bas.
Komut satırından: `gradle assembleDebug` (Gradle 8.9 ve JDK 17 gerekir).

## Yapı

```
app/src/main/java/com/example/adapaneli/
  MainActivity.kt         İzin durumları, paneli başlat/kapat, müzik ve göz ayarları
  IslandService.kt        Pencere, geçişler, sürükleme, fener, zamanlayıcı, şarj, müzik olayları
  IslandView.kt           Siyah ada, okyanus, saat, müzik kartı, kontroller, dokunmalar
  MusicHub.kt             Çalan parçanın son durumu ve medya komutları
  MusicListenerService.kt Aktif medya oturumlarını izler (bildirim erişimi ile)
  GazeService.kt          Ön kamera, yüz ve göz analizi, ön planda çalışan servis
```
