# Полный дамп архитектуры Google Picker v2 и вложений из Brave (`gemini.google.com`)

Снято напрямую по CDP из живой вкладки `gemini.google.com/u/1/` (бандл `m=vLefie` + живой `processSession` protobuf + живые iframe `docs.google.com/picker/v2/home`).

---

## 1. Google Picker v2 (`docs.google.com/picker/v2/home`)

В отличие от устаревшего `gapi.load('picker')` (Picker v1, `protocol=gadgets`, светлая тема, где **Google Фото отключены и всегда пустые**), веб-версия Gemini использует **Google Picker v2** через **`gapi.iframes`** (`https://apis.google.com/js/api.js`):

### 1.1 Инициализация iframe (`_.$ee` / `Zee` / `zge.createIframe`)
1. Загружается `https://apis.google.com/js/api.js` на origin `https://gemini.google.com`.
2. Вызывается `gapi.load('gapi.iframes', callback)`.
3. Открывается iframe через `gapi.iframes.getContext().openChild({...})`:
   - `url`: `"https://docs.google.com/picker/v2/home"`
   - `where`: DOM-контейнер `<div class="picker-iframe-container">` внутри `<div class="picker-api-container content-library dark-mode">`
   - `queryParams`:
     - `req`: `JSON.stringify(ireq)` (см. ниже точные структуры для **Фото** и **Диска**)
     - `hl`: `"ru"`
     - `authuser`: `String(accountIndex)` (`"0"`, `"1"`, ...)
     - `parent`: `"https://gemini.google.com"`
   - `messageHandlers`: `{ "host-message-handler": onIframeMessage }`
   - `messageHandlersFilter`: `gapi.iframes.makeWhiteListIframesFilter(["https://docs.google.com"])`
   - `attributes`: `{ style: { display: "block", width: "100%", height: "100%", border: "none" } }`

### 1.2 Обработка сообщений (`host-message-handler` → `b["iframe-command"]`)
`b["iframe-command"]` — это JSON-массив (или строка JSON-массива) `c`:
- `c[0] === 4` → **LOADED** (пикер загрузился, убрать индикатор загрузки)
- `c[0] === 3` → **CANCEL** (нажат крестик / закрытие)
- `c[0] === 1` → **PICKED** (`age = c[1]`):
  - `age[0]` (`getStatus()`) — статус (`1` = выбрано, `2` = отменено)
  - `age[1]` — массив выбранных элементов `_.sI`:
    - `item[0][0]` (`getId().getId()`) → **`driveId`** (для Диска) или **`mediaKey`** (для Google Фото)
    - `item[1]` (`getName()`) → имя файла
    - `item[6]` (`_.n(c, 7)`) → `mimeType`
    - `item[7]` (`getUrl()`) → `driveUrl` (`https://drive.google.com/...` / `https://docs.google.com/spreadsheets/d/...`)
    - `item[19]` (`_.n(c, 20)`) → `thumbnailUrl` (`https://lh3.google.com/u/{u}/d/{id}=s2048?auditContext=thumbnail` для изображений Диска / URL превью для Фото)
    - `item[22]` (`_.po(c, 23)`) → `sizeBytes`

### 1.3 Точный `ireq` для **Google Фото** (Dark Mode, рабочие фото и альбомы)
```json
[
  "ireq",
  [
    null, null, [1, null, 1], null, 10, [1], null,
    "https://docs.google.com/picker/v2/",
    "Google Фото", "ru",
    null, null, null, null, null, null, null, null, null,
    ["https://gemini.google.com", ":0", 1, 2, [TS_SEC, 0], [TS_SEC, 0], [TS_SEC, 0]],
    null, null, 80, "insert-drive-image", null, null,
    "https://gemini.google.com",
    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
    [1, 1]
  ],
  [
    [3, null, null, null, null, [null, 1, 1, null, 1], null, "Фото",
      null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 10],
    [3, null, null, null, null, [null, null, 2, null, 1], null, "Альбомы",
      null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 11]
  ]
]
```
*(Поле `[1, 1]` в конце config — это `theme = DARK_MODE`!)*

### 1.4 Точный `ireq` для **Google Диска** (Dark Mode, 5 вкладок: Недавние / Мой диск / Общие диски / Доступные мне / Помеченные)
```json
[
  "ireq",
  [
    null,
    [null, null, null, [
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.document-blob\"",
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.spreadsheet-blob\"",
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.presentation-blob\"",
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.document\"",
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.spreadsheet\"",
      "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.presentation\"",
      "application/vnd.google-gemini.gem"
    ]],
    [1, 1, 1], null, 10, [1], null,
    "https://docs.google.com/picker/v2/",
    "Выбрать файлы", "ru",
    null, null, null, null, null, null, null, null, null,
    ["https://gemini.google.com", ":1", 1, 2, [TS_SEC, 0], [TS_SEC, 0], [TS_SEC, 0]],
    null, null, 80, "insert-drive-image", null, null,
    "https://gemini.google.com",
    null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
    [1, 1]
  ],
  [
    [2, null, [null, null, [10, 2], 1, null, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Недавние", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 4],
    [2, null, ["root", null, [4, 1], 1, null, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Мой диск", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 2],
    [2, null, [null, null, null, null, null, null, null, null, null, null, 1, null, null, null, null, null, null, null, [1]], null, null, null, null, "Общие диски", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 8],
    [2, null, [null, null, [7, 2], 1, 1, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Доступные мне", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 3],
    [2, null, [null, null, [4, 1], 1, null, null, 1, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Помеченные", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 7]
  ]
]
```

---

## 2. Точная таблица `fileType` (`_.zD` / `_.Pld` / `_.Qz` + `Old`)

Именно из-за неверного `fileType` (`3` вместо `6`) Google Таблица **`pdn_summary`** не читалась моделью!

| MIME-тип / категория | `fileType` (`Int`) | Примечание |
|---|---:|---|
| `image/*` | **1** | Изображения (в `url` передавать `lh3.google.com/u/{u}/d/{id}=s2048?auditContext=thumbnail`) |
| `video/*` | **2** | Видео *(раньше было перепутано с аудио!)* |
| `text/*` (в т.ч. `text/plain`, `text/csv`, код) | **3** | Текст и CSV |
| `audio/*` | **4** | Аудио *(раньше было перепутано с видео!)* |
| `application/json` | **5** | JSON |
| `application/vnd.google-apps.spreadsheet`, `application/vnd.google-apps.ritz` | **6** | **Google Таблицы** (`pdn_summary`!) |
| `application/vnd.ms-excel`, `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet` | **7** | Excel (`.xls`, `.xlsx`) |
| `application/vnd.google-apps.document`, `application/vnd.google-apps.kix` | **8** | **Google Документы** |
| `application/gzip`, `application/zip` | **9** | Архивы |
| `application/msword`, `application/vnd.openxmlformats-officedocument.wordprocessingml.document` | **10** | Word (`.doc`, `.docx`) |
| `application/pdf` | **11** | **PDF** |
| `application/vnd.ms-powerpoint`, `application/vnd.openxmlformats-officedocument.presentationml.presentation` | **12** | PowerPoint (`.ppt`, `.pptx`) |
| `application/vnd.google-apps.presentation`, `application/vnd.google-apps.punch` | **13** | **Google Презентации** |
| `application/vnd.oasis.opendocument.text` | **14** | OpenDocument (`.odt`) |
| `application/hwp`, `application/hwp+zip` | **15** | Hangul |
| Кодовые/проектные файлы (`_.Nld(filename)`) | **16** | Код |
| `application/vnd.google-apps.folder` | **17** | Папка Google Диска |

---

## 3. Точный формат `FileAttachment` в `StreamGenerate` (`promptArr[3]`)

### 3.1 Google Диск (zero-download, `fileSource = 4`)
```json
[
  null,
  "<filename>",
  null,
  null,
  [
    ["<driveId>"],
    <fileType>,
    "<url: для fileType==1 -> lh3 thumbnailUrl, иначе driveUrl>",
    "<mimeType>"
  ],
  null,
  null,
  null,
  [0]
]
```

### 3.2 Google Фото (zero-download, `fileSource = 6`)
```json
[
  null,
  "<filename>",
  null,
  null,
  null,
  null,
  null,
  [
    ["<mediaKey>"],
    "<mimeType>"
  ],
  [0]
]
```

### 3.3 Блокнот (Notebook, `field 12`)
```json
[
  null,
  "notebook",
  null, null, null, null, null, null, null, null, null,
  [["notebooks/<notebookId>"]]
]
```

---

## 4. Сырые дампы (в `scratch/`)
- `brave_full_picker_dump.txt` (142 KB) — состояние страницы, оба живых `picker/v2/home` URL, `WIZ_global_data`, билдер `zge.createIframe` и proto-классы `_.sI` / `age`.
- `brave_picker_v2_handlers.txt` (18 KB) — обработчики выбора `tgg` (Фото) и Диска (`driveId`, `fileType`, `url`, `thumbnailUrl`).
- `cdp_process_session.json` — живой protobuf-запрос `processSession` для `1792034410970.jpg`.
