# Batarei 0.48 · Calibration Lab

Wear **0.19** без изменений.

## Сделано

- **Calibration Lab** (`CalibrationLabActivity`): статус/паспорт, мастер, датчики, ёмкость, ЗУ, история.
- **CalibrationPassport**: статусы, история k, принятые/отклонённые сессии, откат, algorithmVer `cal-lab-1`.
- **GuidedCalibration**: 9-шаговый мастер; прерывание не портит `chargeCal`; кандидат до подтверждения; контрольный сеанс ±15%.
- **CapacityLab**: оценка ёмкости отдельно от калибровки тока; disclaimer ≠ физ. SOH.
- **ChargerLab**: сравнение провод/Qi, сопоставимые пары, ручной ввод мощности на входе.
- Автокалибровка пишет решения в паспорт; выбросы >25% до 3× не меняют медиану (с записью reject).
- `AnalyticsSync.meta.passport` для межустройственного статуса.
- Тесты: `CalibrationLabTest` + прежние `CalibrationHealthTest`.
- Документы: `docs/calibration-lab-architecture.md`, `docs/calibration-lab-algorithms.md`, `docs/calibration-lab-field-tests.md`.

## Анализ ZF8 ×2.09 (110%)

Сессия 12.12.2026 13:28–15:10: hold 91/102 мин при Δ40 мАч → ложный k. С 0.45 — Reject hold-gate. Lab дополнительно логирует причину в паспорт.

## Сборка

```
./gradlew :app:assembleRelease :app:testReleaseUnitTest
python3 tools/verify_apks.py … --phone 48 0.48 --wear 19 0.19
```

## Публикация OTA

**Опубликовано 13.12.2026 (Europe/Moscow):** `/app` → code **48** / name **0.48**, подпись как у 0.47 (`d7912056…`).

- OTA Drive: `batarei-v0.48.apk` id `1O6Mt2FdsgVQn-GVkDPpp5TBlBlw8hDZF` (sha256 `e649291e…a49eb9`)
- Архив телефон: `batarei-phone-v0.48.apk` id `1HXkI4pNtQUFCnjGN5PE7VRaMIHjAlwQ8`
- Архив часы: `batarei-watch-v0.19.apk` id `1R_Grmf4pAglN5i_pJUCCpi1Zza-aXnry` (sha256 `7d210868…c3e3a4`)
- Исходники: `gauges-v0.48.zip` id `1cZYmJFMYR83PxNEvg5wvmThm8us1W-xp` (sha256 `fabf1290…3c40b`, Git `07f003e`)

Uploader: Script Properties + deployment v4; `publish.py` + byte-check Drive → `setApp`.
