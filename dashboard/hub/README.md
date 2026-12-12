# Battery Hub

Guru-inspired hub-and-spoke дашборд Battery Intelligence: карточки → детали, ContextChip, TrendLabel с polarity, capEst/SOH gates, мультиустройства Ник/Катя.

## Запуск

```bash
cd dashboard/hub
python3 -m http.server 8765 --bind 127.0.0.1
# открыть http://127.0.0.1:8765/
```

Или из `dashboard/`: любой static server; путь `/hub/`.

## Стек

- `shared/metrics.js` + `shared/demo-data.js` — копия `dashboard/shared` (shared-v1; формулы не менять здесь)
- `hub-series.js` — плотные ряды 24ч / T / ток / lanes / история
- Локальный Apache ECharts + IBM Plex (без CDN)
- DOM helpers без `innerHTML` с данными; ECharts `renderMode: 'richText'`

## Экраны

Обзор (hub) · Здоровье · Сеанс · Сигналы · Ещё → батарея / T / ток / сводка / устройства

## Проверка

```bash
node tests/playwright-hub.mjs
```

Viewports: 280, 360, 768, 1280. Не ломает `dashboard/cluster`, `tracebench/`, `nit-chronicle/`.
