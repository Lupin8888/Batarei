# Batarei 0.47 · диагностика и калибровка (§5)

Wear **0.19** без изменений. OTA не публиковалась.

## Сделано
- `CalibrationHealth` — проверки датчиков/калибровки/SOH/моделей + аудит hold-gate
- `CalibrationSession` — режим сессии, достаточность, CSV
- Экран диагностики: findings, программа измерений, сессия, экспорт
- Тесты `CalibrationHealthTest`
- `docs/diagnostics-calibration.md`

## Не сделано
- Публикация `/app`
