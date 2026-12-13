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

Требуется производственный `BATAREI_KEYSTORE` (тот же сертификат, что 0.47). CI-ключ подходит только для чистой установки / проверки пайплайна, не для обновления уже установленных устройств.
