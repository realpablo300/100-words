# CONTEXT.md — Проєкт «100 слів PL»

Працюємо над офлайн Android-застосунком **«100 слів PL»** (`pl.nauka.polski100slow`) для вивчення польської мови українцями. Спілкуйся зі мною українською мовою, коротко й по суті.

## Архітектура проєкту
- `app/src/main/assets/index.html` — весь UI, CSS, JS, 5 режимів (Картки, Тест, Пари, Письмо з польськими діакритиками, Словник) та база слів у масиві `WORDS`.
- `app/src/main/java/pl/nauka/polski100slow/MainActivity.java` — WebView + нативна озвучка через системний Android `TextToSpeech (pl-PL)` і JS-міст `window.AndroidTTS` (`speak(text, rate)`, `stop()`, `isReady()`, `isPolishAvailable()`, `openTtsSettings()`) зі зворотним викликом `window.onAndroidTtsStatus(ready, polishAvailable)`.
- `app/src/main/AndroidManifest.xml` — конфігурація `MainActivity` та обов'язковий тег `<queries>` для `android.intent.action.TTS_SERVICE` (потрібен для роботи озвучки на Android 11+).
- `app/build.gradle` — `compileSdk 34`, `minSdk 24`, `targetSdk 34`, Java 17, без зайвих зовнішніх залежностей.
- `.github/workflows/build-apk.yml` — автозбірка APK через GitHub Actions (JDK 17 + Gradle 8.7).

## Правила, які не можна ламати
1. **Повний офлайн:** не додавай у `index.html` зовнішні CDN-скрипти, шрифти чи стилі — застосунок має працювати без інтернету.
2. **Озвучка:** не видаляй і не перейменовуй JS-міст `AndroidTTS`, функцію `speakPL()` та блок `<queries>` у `AndroidManifest.xml`. У WebView на Android браузерний `speechSynthesis` не працює, тому озвучка має йти саме через `window.AndroidTTS`.
3. **Збереження прогресу:** зберігай зворотну сумісність із ключем `localStorage` (`polski_100_android_v1`) та полями `learned` і `hard`. Додаючи нові слова, використовуй нові унікальні `id` (від 101 і вище) і не змінюй `id` наявних слів 1–100.
4. **Чистота коду:** після правок у `index.html` перевіряй синтаксис JS і коректне екранування лапок та апострофів (зокрема в українських словах і прикладах).
5. **Збірка APK:** зберігай сумісність із Gradle 8.7, AGP 8.5.2 та Java 17. Перед кожною новою збіркою збільшуй `versionCode` (і за потреби `versionName`) в `app/build.gradle`.
6. **Очищення від старого ZIP-сценарію (якщо ще актуально):** якщо в репозиторії досі є вихідний `.zip`-архів або крок `Unpack ZIP project` у `.github/workflows/build-apk.yml`, прибери їх, щоб APK збирався напряму з розпакованих файлів проєкту.

## Поточне першочергове завдання: налаштування постійного підпису APK
Спочатку коротко оглянь структуру відкритого проєкту й підтверди, що бачиш усі ключові файли. Після цього налаштуй постійний підпис Release APK для збірки в GitHub Actions, щоб нові версії ставилися поверх старих без втрати прогресу. Виконай кроки суворо в такому порядку:

1. Додай у корінь проєкту файл `.gitignore` (або доповни наявний), обов'язково внісши туди `*.jks`, `*.keystore` та `keystore_base64.txt`.
2. Перевір у терміналі, чи доступний `keytool`.
   - Якщо так — згенеруй постійний ключ `release.jks` (alias `polski100`, RSA 2048, validity 10000) в **окремій папці поза цим репозиторієм** (наприклад, `../Polski100Slow_Keys/release.jks`) з надійним випадковим паролем і конвертуй його в один рядок Base64 у файл `../Polski100Slow_Keys/keystore_base64.txt`.
   - Якщо `keytool` не знайдено — повідом про це й зупинись перед налаштуванням підпису.
3. Онови `app/build.gradle`: додай `signingConfigs.release` із читанням змінних середовища `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, прив'яжи його до `buildTypes.release` і збільш `versionCode` на 1 (`versionCode 2`, `versionName "1.1"`).
4. Онови `.github/workflows/build-apk.yml`:
   - додай крок декодування `secrets.KEYSTORE_BASE64` у `release.jks` (із видаленням переносів рядків `tr -d '\r\n '`);
   - перемкни збірку на `gradle assembleRelease --no-daemon` з передачею 4 секретів (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`);
   - вивантажуй `app/build/outputs/apk/release/app-release.apk` як артефакт `Polski100Slow-Release-APK`;
   - прибери старий крок `Unpack ZIP project`, якщо він ще присутній.
5. Виконай `git status` і переконайся, що файли ключа та Base64 **не** потрапляють у комміт.
6. **ЗУПИНИСЯ перед `git push`:** виведи мені шлях до папки з `release.jks` та `keystore_base64.txt`, а також значення `KEYSTORE_PASSWORD`, `KEY_ALIAS` і `KEY_PASSWORD`, щоб я додав 4 секрети в GitHub (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) і зберіг резервну копію ключа. Лише після мого підтвердження роби `commit` і `push`.
