# Диагностика и калибровка (ТЗ §5)

> С 0.48 основной UI — **Calibration Lab** (`CalibrationLabActivity`). Этот документ описывает ядро 0.47+; см. также `calibration-lab-architecture.md`, `calibration-lab-algorithms.md`.

## Hold-отсев
`ChargeMath.MAX_CAL_HOLD_RATIO = 0.35`. Сессии вроде ZF8 (hold ≈89%) → `CalibrationDecision.Reject`; k не обновляется. Проверка: `CalibrationHealth.verifyHoldGate`.

## Проверки (`CalibrationHealth.analyze`)
| id | Суть |
| --- | --- |
| stuck / stuck-cur / stuck-pct | зависший ток/% на ЗУ |
| gaps | дыры интервалов на зарядке |
| unit | мА vs мкА по порядку величины |
| cal / android | стабильность k, CV, сброс при смене FINGERPRINT |
| mv | напряжение АКБ 3000…4600 мВ (не вход ЗУ) |
| pwr | правдоподобность W; без калибровки — только порядок |
| soh | ≥3 валидных capEst |
| hold | инфо о длинных порогах |
| model | Fold/Samsung / Pixel подсказки |

## Режим сессии
`CalibrationSession`: старт → tick (hold/integ) → достаточность (+30%, ≥300 мАч, hold≤35%, integ≥80%) → CSV в `Downloads/Батареи/`.
Это сверка на **аккумуляторе**, не калибровка зарядного блока.

## Программа измерений
Если данных мало — шаги на экране диагностики (без лишних замеров, если всё уже достаточно).
