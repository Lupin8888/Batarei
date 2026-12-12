# Batarei 0.47 · диагностика и калибровка (§5)

Wear **0.19** без изменений.

**Опубликовано 12.12.2026:** `/app` → code **47** / name **0.47**, подпись `d7912056…` (как 0.44/0.45).  
OTA Drive id `1Kqbb0DTTAeDyMMeafysswgZ0DrCst_kB`. Архив: телефон `1TFt3pVzsMSqZBaUdG6CC2YoFYCQgZuuU`, часы `1njadbOhnppit0MKj1pNvfurAI7Hg-l9E`, исходники `16Hr-8iU8j75ctYIIGIri-0cBX39hJ_rI`.  
CI PR #4: Verify Android APK **success** (runs на ba361a6).

## Сделано
- `CalibrationHealth` — проверки датчиков/калибровки/SOH/моделей + аудит hold-gate
- `CalibrationSession` — режим сессии, достаточность, CSV
- Экран диагностики: findings, программа измерений, сессия, экспорт
- Тесты `CalibrationHealthTest`
- `docs/diagnostics-calibration.md`

## Не сделано
- Публикация `/app`
