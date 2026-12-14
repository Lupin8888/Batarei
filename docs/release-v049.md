# Batarei 0.49 · SoH passport + charger SUM

Wear **0.19** без изменений.

## Исправления

1. **Паспорт Fold/ZF8 ≈ 4400 мАч** (`DevicePassport`): подсказка по модели; миграция ошибочных 4000→4400; SoH >105% или <50% → `sohQuality=unreliable` в аналитике и CapacityLab.
2. **Типы ЗУ с « (смена)»** в SUM: `ChargerLab.aggregateByType(mergeShifted=true)` и `metrics.js` `aggregateChargerTypes` / `baseChargerType` — итог сессий = числу строк (70/70), без потери «провод (сеть) (смена)».
3. Shared metrics **v2**: `sohQuality`, `suggestPassportMah`, `chargingAvgW`, enum типов со сменой.

## Таблица

В «Сводка_и_прогноз»: паспорт ZF8 **4400**; блок типов ЗУ включает все варианты / сливает «смена» (сумма 70).

## Сборка

```
./gradlew :app:assembleRelease :app:testReleaseUnitTest
python3 tools/verify_apks.py … --phone 49 0.49 --wear 19 0.19
```

## Публикация OTA

**Опубликовано 14.12.2026:** `/app` → code **49** / name **0.49**, подпись `d7912056…`.

- OTA Drive: `batarei-v0.49.apk` id `12cidxeHGAszaui-_-Ym2mTlwYJooK6_o` (sha256 `ea4174b2…81a11`)
- Архив телефон: `batarei-phone-v0.49.apk` id `1wwTNr9SaBsf68SH5FVGZM6JC5pscxraF`
- Архив часы: без изменений `1R_Grmf4pAglN5i_pJUCCpi1Zza-aXnry`
- Исходники: `gauges-v0.49.zip` id `1ELVCTbdSjccTpBq6bF9qItD8U8Kg5Tsd` (Git `dde0aa6`)
