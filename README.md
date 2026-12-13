# pdf2tz

Сервис готовит черновик технического задания на техническое обслуживание медицинского изделия по PDF-инструкции. Backend извлекает текст, выбирает относящиеся к обслуживанию фрагменты с помощью локальной BGE-M3, передаёт их через RouterAI выбранной LLM и формирует DOCX и отдельный список расходников. Frontend находится в Git submodule `frontend`.

Готовый документ нужно сверять с исходной инструкцией: модель может пропустить работу, неверно определить периодичность или добавить неподтверждённую деталь. Для обработки нужен PDF с текстовым слоем размером до 200 МБ; OCR сканов в этой версии нет.

## Быстрый запуск через Docker Compose

Нужны Docker Engine / Docker Desktop с Compose v2, доступ в интернет для установки BGE-M3 и запросов RouterAI, а также Bash и `curl` для скрипта установки модели. На Windows команды Bash выполняйте в Git Bash или WSL. Для приложения с BGE-M3 ориентируйтесь на 3–5 ГБ свободной RAM; файлы модели занимают около 600 МБ.

Все команды выполняются **из корня этого репозитория**. При новом checkout сначала инициализируйте submodule:

```bash
git submodule update --init --recursive
```

При публикации новой версии сначала отправьте коммит `frontend` в его репозиторий, затем коммит backend с обновлённым указателем submodule. Иначе новый checkout не сможет получить нужную ревизию frontend.

1. Создайте локальный файл конфигурации и впишите в него собственный ключ RouterAI:

   ```bash
   cp .env.example .env
   ```

   В `.env` задайте `ROUTERAI_API_KEY=ваш_ключ`. Если порт `8080` уже занят, измените `PDF2TZ_FRONTEND_PORT`, например на `8088`, и используйте этот порт в адресах ниже. Файл `.env` исключён из Git. Не вставляйте ключ во frontend, `VITE_*` переменные, README или Dockerfile. `ROUTERAI_BASE_URL` обычно оставляют равным `https://routerai.ru/api/v1`.

2. Один раз установите закреплённую ONNX-модель BGE-M3 в каталог, указанный как `PDF2TZ_EMBEDDING_MODEL_HOST_PATH` в `.env`:

   ```bash
   ./scripts/install-bge-m3.sh "$(pwd)/.local/models/bge-m3"
   ```

   В `.env.example` уже указаны `PDF2TZ_EMBEDDINGS_ENABLED=true` и `PDF2TZ_EMBEDDING_MODEL_HOST_PATH=./.local/models/bge-m3`. Убедитесь, что после установки есть `.local/models/bge-m3/model.onnx` и `tokenizer.json`. Модель устанавливается один раз и повторно при каждом запуске не скачивается.

3. Соберите и запустите оба контейнера:

   ```bash
   docker compose up -d --build
   docker compose ps
   ```

4. Откройте `http://localhost:8080`. Для проверки API через Bash:

   ```bash
   curl --fail http://localhost:8080/api/v1/maintenance/models
   ```

   В Windows PowerShell используйте `curl.exe` вместо `curl` или `Invoke-WebRequest -UseBasicParsing`.

Первый рабочий запрос с PDF обращается к RouterAI и может тарифицироваться. Пустой `ROUTERAI_API_KEY` не мешает старту контейнера и просмотру списка моделей, но генерация завершится ошибкой `LLM_NOT_CONFIGURED`.

## Адреса и доступ с другого компьютера

| Режим | Адрес | Что доступно |
| --- | --- | --- |
| Docker Compose на той же машине | `http://localhost:8080` | Интерфейс и `/api/*` через Nginx |
| Docker Compose на сервере | `http://<IP_сервера>:8080` | То же, если порт открыт в firewall |
| Backend внутри сети Compose | `http://backend:8081` | Только контейнеры той же сети |
| Backend при отдельном локальном запуске | `http://localhost:8081` | API без frontend |

Порт хоста задаётся `PDF2TZ_FRONTEND_PORT` в корневом `.env`, например `8088`. В текущем `compose.yaml` он публикуется на всех интерфейсах хоста. Имя хоста, домен и HTTPS не создаются приложением автоматически: для адреса вида `https://<ваш_домен>` настройте DNS, TLS и внешний reverse proxy отдельно. При внешнем тестировании закройте доступ авторизацией и ограничением запросов на reverse proxy или в частной сети: в приложении пока нет учётных записей, а запрос генерации расходует ключ RouterAI.

Backend в Compose напрямую наружу не публикуется. Nginx frontend-контейнера передаёт `/api/*` на `backend:8081`; в браузере `VITE_API_BASE_URL` должен оставаться пустым. Полный PDF загружается на backend; в RouterAI для генерации передаётся текст выбранных фрагментов, а не файл PDF или embeddings. Если включён поиск регистрационного номера, backend также обращается к реестру Росздравнадзора.

## Управление и проверка

```bash
docker compose logs -f backend frontend
docker compose restart
docker compose down
```

`docker compose down` останавливает контейнеры, не удаляя установленную на хосте BGE-M3. Для обновления кода после изменения ветки и submodule снова выполните `docker compose up -d --build`. Не добавляйте `.env` или файлы модели в коммиты.

Если backend не стартует, сначала проверьте `docker compose logs backend`, наличие `model.onnx` и `tokenizer.json` и соответствие `PDF2TZ_EMBEDDING_MODEL_HOST_PATH` реальному каталогу. Переменная `PDF2TZ_EMBEDDING_MODEL_PATH` из `.env.example` относится к отдельному запуску backend; Compose задаёт контейнерный путь `/models/bge-m3` самостоятельно. Для проверки без внешнего реестра можно временно задать `PDF2TZ_REGISTRATION_LOOKUP_ENABLED=false` в `.env`.

## Локальная разработка без Compose

Нужны Java 21 для backend и Node.js 22+ для frontend. Установите BGE-M3 по шагу 2 выше. В PowerShell из корня репозитория запустите backend:

```powershell
$env:ROUTERAI_API_KEY = 'ваш_ключ'
$env:PDF2TZ_EMBEDDINGS_ENABLED = 'true'
$env:PDF2TZ_EMBEDDING_MODEL_PATH = (Resolve-Path .\.local\models\bge-m3).Path
.\gradlew.bat bootRun
```

В другом терминале запустите frontend:

```powershell
cd frontend
npm ci
npm run dev
```

Откройте адрес Vite, обычно `http://localhost:5173`. Его proxy направляет `/api/*` на `http://localhost:8081`. Файл `frontend/.env.example` описывает настройку proxy; ключ RouterAI нужен **только backend**. Для backend проверок выполните `.\gradlew.bat test bootJar`, для frontend — `npm run build`. Подробнее об интерфейсе — в [frontend/README.md](frontend/README.md), о модели поиска — в [docs/local-embeddings.md](docs/local-embeddings.md).
