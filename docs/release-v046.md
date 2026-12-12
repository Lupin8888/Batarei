# Batarei 0.46 · sync, baseline, alerts

Ветка продолжает PR Battery Intelligence. **Wear остаётся 0.19** (без нужды не повышали). Публикация в `/app` — только по согласованной процедуре (не в этом коммите).

## Инженерные изменения (§3, §4, §14, §16)

1. Стабильный `DeviceIdentity` + aliases; исследование в `docs/device-key-stability.md`.
2. `AnalyticsSync` schema 2: автосводки day/week/month, nights, compact series, alerts, pending/ack sid.
3. Защита Google Sheets «Зарядки»: кэш `sheetSentSids`, схема 20 столбцов без изменений.
4. `BaselineAlerts`: долгосрочный эталон (медиана/MAD) vs EWMA-профиль; уровни; объяснения; streak/cooldown; температура 38/41/45 без baseline.
5. `FamilyAccess` + rules: добровольный read grant.
6. Карта показателей: `docs/metrics-map-baseline-alerts.md`.

## Не в этом этапе
- §5 диагностика/калибровка (следующая задача).
- Редизайн дашбордов §6–12.
- Выпуск OTA 0.46.

## Тесты
См. `BaselineAlertsTest`, существующие `BatteryAnalyticsTest` / `SheetTest`.
