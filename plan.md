# Plan: Sesli yazmada gerçek kayıp/sıra riskleri

Kapsam: yalnızca doğrulanmış sorunlar. Her madde kod + cihaz logu + dokümanla sınanmıştır (bkz. "Doğrulama özeti").
Dokunulmayacak: `SpeechRecognizerHook.java`, `VoiceActivityDetector.java`, `WhisperClient.java` (5 sn OkHttp zaman aşımları kullanıcı kararıdır, değişmez), `ConfigManager.java`, 300 ms gürültü kapısı, VAD eşikleri, cancel/destroy semantiği.
Değişecek: `audio/AudioRecorderManager.java`, yeni `audio/SegmentSequencer.java`, testler (`src/test/.../audio/`).
Yöntem: TDD (önce kırmızı test, sonra yeşil), her madde ayrı commit. Sensitive repo değil; remote push yok.

## Doğrulama özeti

| # | İddia | Karar |
|---|-------|-------|
| 1 | Cümleler ters sırada yazılabilir | GERÇEK (düşük-orta olasılık, kodla kanıtlı) |
| 2 | Drain watchdog retry'ı keser | KISMEN GERÇEK (dar durum + benim 8000→5000 değişikliğim kötüleştirdi) |
| 3 | Çok uzun kesintisiz konuşma 5 sn'de çöker | KANITLANAMADI, plana alınmadı |
| 4 | AudioRecord.read hata → sonsuz döngü | GERÇEK ama nadir (yalnız ERROR_DEAD_OBJECT/INVALID_OPERATION), ucuz düzeltme |
| 5 | Bağlam zinciri sırası bozulur | Ayrı sorun değil; #1'in sonucu, #1 ile birlikte düzelir |

Kanıtlar:
- #1: `WhisperClient.transcribeInternal` her segment için bağımsız `call.enqueue` yapar (paralel). `AudioRecorderManager.processSentenceSegment` sonucu tamamlanma sırasına göre `mainHandler.post(onPartialResults)` ile yazar (satır ~441-449). `segmentExecutor` tek iş parçacığıdır ama yalnızca isteği başlatır, sonucu sıralamaz. Retry (400/800/1200 ms) bu sıralamayı bozabilir. Cihaz logunda şimdiye dek tersine sıra GÖZLENMEDİ (gecikmeler 0.3-0.5 sn; yalnız bir kez 2.3 sn). Tetik: ardışık iki segmentten ilkinin diğerinden >~2.7 sn geç dönmesi (retry, zaman aşımı, ağ dalgalanması).
- #2: Watchdog `stopListening` anında başlar (AudioRecorderManager:~758-766), retry ile uzamaz. Cihazda autoStop=3000 ms, yani `autoStop` yolunda segment zaten ~3 sn havadadır; asıl zayıf yer elle durdurmada tail segmenti: 1. deneme 5 sn zaman aşımına kadar sürer, watchdog (5 sn) aynı anda kapatır, retry'a hiç sıra gelmez. Hızlı hatalarda (503, bağlantı reddi, 429) retry çalışır. Ayrıca watchdog tetiklenince sırada bekleyen tamamlanmış sonuçlar da kaybolur (P1 ile birlikte ele alınmalı).
- #3: `writeTimeout`/`readTimeout` TOPLAM süre değil, tek I/O işlemi içindeki hareketsizlik süresidir; `callTimeout` tanımlı değil (OkHttp varsayılanı 0 = sınırsız). İlerleyen yavaş yükleme zaman aşımına uğramaz. 2 dk konuşma ≈ 3,8 MB WAV, Groq dosya sınırının çok altında. VAD cümleyi 1 sn sessizlikte keser; doğal konuşmada bu olur. Cihazdaki en uzun segment ≈ 119 KB (~3,7 sn). Kanıt yok.
- #4: Cihaz Android 17 (SDK 37). Android 10+'ta mikrofonu başka uygulama alırsa AudioRecord hata DÖNDÜRMEZ, sessizlik (sıfır) verir (developer.android.com/media/platform/sharing-audio-input); VAD sessizlik görür, autoStop kapatır. Yani "telefon çağrısı → -3" iddiası bu cihaz için yanlış. Gerçek tetik: `ERROR_DEAD_OBJECT (-6)` (audioserver yeniden başlar), `ERROR_INVALID_OPERATION (-3)`. Kod (`AudioRecorderManager:912`) negatif değeri hiç işlemiyor: sıcak döngü, VAD'a veri yok, autoStop kurulmaz, kullanıcı 10 dk oturum zaman aşımına kadar boşa konuşur. Aynı sınıf hata expo/expo#52261'de belgelenmiş.

## P1 - Sıralı teslim (Segment sıralayıcı)  [#1, #5]

Tasarım: paralel istek korunur (gecikme artmaz), teslim sıralanır.
- Yeni saf Java sınıf `SegmentSequencer` (Android bağımlılığı yok, birim test edilebilir):
  - `int reserve()` -> artan sıra no (segment havaya çıkarken, `inFlightSegments++` ile aynı noktada)
  - `void complete(int seq, String text)` / `void fail(int seq)` -> yuva kapanır
  - Ardışık dolu yuvalar sıra ile `Consumer<String>` emitter'a verilir; `fail` ve boş metin yuvayı atlatır (sonraki bloke olmaz)
  - `void flushCompleted()` -> bekleyen tamamlanmış yuvaları sırayla yayar, tamamlanmamışları atlar
  - `void reset()` -> oturum değişiminde
  - `synchronized`; emitter `mainHandler.post` yapar.
- `AudioRecorderManager`:
  - `processSentenceSegment` ve tail bloğu: `onSuccess` -> `sequencer.complete(seq, text)`; retry tükenince `sequencer.fail(seq)`.
  - `appendContextText` çağrısı emitter'a (teslim anına) taşınır -> bağlam zinciri sıralı olur. Not: B, A dönmeden gönderildiyse B'nin prompt'unda A'nın kelimeleri yoktur; paralelliğin doğal sınırı, kabul edilir (prompt isteğe bağlı).
  - `startRecording`/`cancel`/`stopSessionOnEditorCleared`: `sequencer.reset()`.
  - Log: `committed (seq N)`; sıra dışı tamamlanan için `held until seq N-1`.
- Önce yazılacak testler (`SegmentSequencerTest`):
  1. seq1 seq0'dan önce tamamlanır -> yayın sırası 0,1
  2. seq0 `fail` -> seq1 hemen yayılır
  3. boş metin yuvayı atlatır
  4. `flushCompleted`: seq0 bekliyor, seq1 hazır -> seq1 yayılır, seq0 sonradan gelirse atılır
  5. `reset` sonrası eski seq yok sayılır
  6. çok iş parçacıklı 200 yuva rastgele sırayla -> çıkış tam sıralı
- Kabul: `./gradlew testDebugUnitTest` yeşil; mevcut 7 test bozulmaz.

## P2 - Drain watchdog  [#2]

- Önce karar (aşağıda K1). Öneri: 5000 -> 8000 ms (benim önceki turdaki kendi inisiyatifli değişikliğimi geri al; sizin isteğiniz yalnız OkHttp zaman aşımıydı).
- Sabit adlandırılır: `static final long DRAIN_WATCHDOG_MS` (testte okunabilsin, magic number olmasın).
- Watchdog tetiklenince `deliverFinalResults` ÖNCESİ `sequencer.flushCompleted()` çağrılır (P1 bağımlı): gelmiş metin kaybolmaz.
- Test: `DRAIN_WATCHDOG_MS` değeri; watchdog-flush sırası (P1 testi 4 ile birlikte).
- Kabul: unit testler yeşil. Not: retry zinciri en kötü ~17 sn sürer (3x5 sn + 2,4 sn); hiçbir makul watchdog bunu kapsamaz. Retry yalnız hızlı hatalar için etkilidir. Bu bilinçli sınır, değiştirilmez.

## P3 - AudioRecord okuma hatası  [#4]

- `RecordingRunnable.run`: `read < 0` ise: tek satır log (`AudioRecord read error <kod>`), döngüden çık, `mainHandler.post(() -> stopListening())` (eldeki sesin tail olarak çevrilip oturumun düzgün kapanması için; `onError` yerine bu seçilir çünkü konuşulanı korur).
- Saf yardımcı: `static boolean isFatalReadResult(int r)` (`r < 0`) ve test: -1,-2,-3,-6 true; 0, 640 false.
- Kabul: unit test; mevcut davranış (`read > 0`) değişmez.
- Cihaz doğrulaması: üretilemez (audioserver'ı öldürmek riskli), yalnız unit test + normal diktede regresyon yok kontrolü.

## Yapılmayacaklar
- #3 için zorla bölme (MAX segment süresi): kanıt yok. İstenirse sonra ayrı kararla (örn. 60 sn) eklenir.
- WhisperClient zaman aşımları, VAD, hook, 300 ms eşiği, `cancel`/gönder davranışı.

## Uygulama sırası ve teslim
1. P1 testleri (kırmızı) -> `SegmentSequencer` -> entegrasyon -> yeşil -> commit
2. P2 (K1 kararına göre) -> commit
3. P3 testi -> düzeltme -> commit
4. `./gradlew testDebugUnitTest assembleDebug assembleRelease`
5. `scp` + `ssh phone "pm install -r ..."` + `am force-stop com.touchtype.swiftkey`
6. Normal diktede logcat: `committed (seq N)` sıralı, hata/watchdog yok

## Kararlar (kullanıcı yetkisiyle verildi)
- K1: Watchdog 8000 ms (sabit `DRAIN_WATCHDOG_MS`). OkHttp zaman aşımları sahadaki gecikmeye göre yeniden ayarlandı: connect 3000, write 4000, read 4000 ms. Gerekçe: sıcak istek 0,34-0,59 sn (medyan ~0,45), soğuk bağlantı en çok ~2,3 sn (n=11). 4000 + 400 (backoff) + ~2500 (soğuk retry) = 6900 < 8000, yani bir takılma + bir başarılı retry watchdog'a sığar. Test: `testDrainWatchdogBudgetCoversOneStalledAttemptPlusRetry`.
- K2: Mikrofon okuma hatasında eldeki konuşma çevrilip oturum düzgün kapatılır (`stopListening`), `onError` verilmez. Nadir senaryo, minimal düzeltme.

## Durum
P1, P2, P3 uygulandı; `./gradlew testDebugUnitTest assembleDebug assembleRelease` yeşil (17 test).
