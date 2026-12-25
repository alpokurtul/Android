# Ada Paneli

iPhone'daki Dinamik Ada'ya benzer, Android'de ekranın üstünde duran küçük bir panel.
Dokununca genişleyip saat, tarih ve pil durumunu gösterir.

## Gereksinimler

- Android 8.0 (API 26) ve üzeri
- "Diğer uygulamaların üzerinde göster" izni (uygulama ilk açılışta sorar)

## APK'yı indirip kurmak

1. Repodaki **Actions** sekmesine gir, **APK derle** çalışmasını aç.
2. Yeşil işaretli son çalışmanın altındaki **ada-paneli-apk** artifact'ini indir.
3. İndirilen zip'i aç, içindeki `app-debug.apk` dosyasına dokun.
4. Dosya yöneticisine veya tarayıcıya "Bilinmeyen uygulamaları yükle" izni ver.
5. Kurduktan sonra uygulamayı aç, izni ver, **Paneli başlat**'a bas.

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

4. `ada-paneli.jks` dosyasını ve `.b64` dosyasını güvenli bir yere yedekle.
   Kaybedersen aynı imzayla bir daha güncelleme yapamazsın. Bu dosyalar repoya girmez (`.gitignore` engeller).

## Yerelde derlemek

Android Studio ile repo klasörünü aç, **Run** tuşuna bas.
Komut satırından: `gradle assembleDebug` (Gradle 8.9 ve JDK 17 gerekir).

## Yapı

```
app/src/main/java/com/example/adapaneli/
  MainActivity.kt     İzin durumunu gösterir, paneli başlatır ve kapatır
  IslandService.kt    Overlay panelini çizer, animasyonu ve bilgileri yönetir
```
