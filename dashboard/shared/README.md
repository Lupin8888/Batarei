# Battery Intelligence — shared foundation for prototypes

Общая основа для трёх дизайнерских HTML/JS-прототипов. **Три концепции здесь не лежат** — их делают отдельные воркеры на этих файлах.

| Файл | Назначение |
|------|------------|
| [`design-brief.md`](./design-brief.md) | Что уже есть, ошибки Sheets-дашборда, требования DI, референсы |
| [`metrics-map.md`](./metrics-map.md) | Карта показателей (люди) |
| [`metrics.js`](./metrics.js) | Та же карта + чистые формулы из приложения (код) |
| [`demo-data.js`](./demo-data.js) | Обезличенные демо-данные для всех трёх прототипов |
| [`architecture.md`](./architecture.md) | Сравнение вариантов будущего дашборда и рекомендация |

Копии брифа и карты также: Project `docs/` и папка [Dashboard Intelligence](https://drive.google.com/drive/folders/1C4OrCQ0y8-9xU2h0ajRr-6smZU5V19j3) на Drive.

**Правила для прототипов:** один набор данных; `null` = пропуск (не ноль); формулы только через `metrics.js`; происхождение данных — поле `provenance`; без секретов и реальной телеметрии.
