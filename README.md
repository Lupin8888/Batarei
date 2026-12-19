# Батареи

Android-приложение показывает заряд телефонов, часов, Bluetooth-устройств и Geely. Телефон синхронизируется через Firebase после входа через Google, а с часами обменивается данными через Wear OS Data Layer. Отчёты о зарядках накапливаются локально и отправляются через Google Sheets API после авторизации.

- app — приложение телефона, сервис сбора данных, виджеты, аналитика батареи (графики, ночной расход, отчёты), Calibration Lab (паспорт, мастер, ёмкость, ЗУ) и выгрузка в Google Sheets.
- wear — приложение часов, плитка, четыре источника данных для циферблата и приём обновлений.
- shared — модель данных, форматы сообщений Wear OS и общие элементы отображения.
- apps-script — импорт Geely и загрузчик APK для канала обновлений.
- [Аудит 0.43](docs/audit-v043.md) · [0.44](docs/release-v044.md) · [0.45](docs/release-v045.md) · [0.47](docs/release-v047.md) · [Calibration Lab 0.48](docs/release-v048.md) · [0.49](docs/release-v049.md) · [Безопасность (без ломки OTA)](docs/security-mitigations-049.md) · [Calibration Lab 0.48](docs/release-v048.md)

## Сборка

Нужны JDK 17, Android SDK 35 и Build Tools 34.0.0 и 35.0.0. Настройте ANDROID_HOME или локальный local.properties. Для облачных функций скопируйте firebase.properties.example в firebase.properties и заполните значения разрешённого Firebase-проекта и Google Sheets. Без файла приложение собирается в автономном режиме.

Телефон и часы должны иметь одинаковые application ID и сертификат подписи. Передайте путь к ключу в BATAREI_KEYSTORE, остальные параметры в BATAREI_STORE_PASSWORD, BATAREI_KEY_ALIAS и BATAREI_KEY_PASSWORD. Для локальных проверок используйте отдельный тестовый ключ. Такой APK подходит для чистой установки. Обновление установленного приложения требует того же сертификата либо проверенной цепочки ротации.

    ./gradlew :app:assembleRelease :app:testReleaseUnitTest :wear:testReleaseUnitTest :shared:testReleaseUnitTest
    python3 tools/verify_apks.py app/build/outputs/apk/release/app-release.apk \
      --build-tools "$ANDROID_HOME/build-tools/35.0.0" \
      --phone 49 0.49 --wear 19 0.19 --wear-apk wear/build/outputs/apk/release/wear-release.apk

CI использует временную подпись и проверяет готовые APK.

## Обновления

Телефон слушает открытый для чтения узел Firebase /app и сравнивает code со своим versionCode. Пользователь скачивает APK и подтверждает установку. APK часов вложен в assets/watch.apk. Телефон отправляет его по Data Layer, когда версия часов ниже wearVersionCode.

Команда python3 tools/publish.py <apk> выполняет локальную проверку. Штатный same-cert выпуск: задайте BATAREI_RELEASE_CERT_SHA256 (отпечаток действующего сертификата), BATAREI_UPLOADER_URL и BATAREI_UPLOADER_TOKEN, затем --publish. Для выпуска с ротацией дополнительно задайте отличный BATAREI_PREVIOUS_CERT_SHA256 и используйте APK из tools/build_rotated_release.py. Публикация требует актуального развёртывания загрузчика и соответствующего firebase.properties. Условия допуска приведены в инструкции выпуска.

## Apps Script и Firebase

В проекте Geely задайте Script Properties FIREBASE_DB_URL, GEELY_JOURNAL_ID и, если ещё обслуживаются старые версии, LEGACY_GROUP. В проекте загрузчика задайте FIREBASE_DB_URL, UPLOAD_TOKEN и при необходимости LEGACY_GROUP и ARCHIVE_FOLDER_ID. У обоих скриптов должен быть доступ к нужным ресурсам от имени владельца.

Правила Realtime Database находятся в database.rules.json. Текущий клиент использует вход через Google и данные в /s/<uid>. Для чтения Geely требуется подтверждённый аккаунт из списка допуска. Для экспорта отчётов пользователь нажимает «Подключить Таблицу» и выдаёт разрешение Google Sheets выбранной учётной записи.
