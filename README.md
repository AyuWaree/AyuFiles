# AyuFiles

Быстрый Android-файловый менеджер на Kotlin и Jetpack Compose с поддержкой Root, FTP/FTPS/SFTP, SSH-терминала и встроенного Wi-Fi FTP-сервера.

## Возможности
- **Проводник с вкладками:** локальная память, Root (`/`), удалённые серверы в одном окне, хлебные крошки, поиск, сортировка, список и сетка.
- **Операции с файлами:** копирование, вырезание, переименование, удаление, ZIP-архивация и распаковка, подсчёт MD5 / SHA-256, сквозной перенос между `Local ↔ Root ↔ SFTP ↔ FTP`.
- **Root-доступ (`su`):** на базе `libsu` (Magisk / KernelSU / KernelSU Next), отображение прав и владельцев, редактирование `chmod` / `chown`, работа с симлинками.
- **Сеть:** клиент FTP, FTPS (Explicit / Implicit TLS), SFTP (пароль или приватный SSH-ключ) и встроенный интерактивный SSH-терминал с поддержкой ANSI-цветов.
- **Встроенный Wi-Fi FTP-сервер:** запуск в фоне (Foreground Service), `PASV`/`EPSV`/`PORT`, `MLSD`/`LIST`, UTF-8, режим «Только чтение».
- **Встроенные просмотрщики:** текстовый/код-редактор (сохранение в Local, Root, SFTP/FTP) и просмотрщик изображений с масштабированием.
- **Безопасность:** сохранённые пароли и SSH-ключи шифруются локально через `AndroidKeyStore` (AES-GCM).

## Сборка
```bash
# Полная версия (с установкой APK)
./gradlew :app:assembleDirectRelease

# Версия без REQUEST_INSTALL_PACKAGES (для магазинов приложений)
./gradlew :app:bundlePlayRelease
```

Для релизной подписи создайте `keystore.properties` в корне проекта:
```properties
storeFile=upload-keystore.jks
storePassword=...
keyAlias=...
keyPassword=...
```

## Contributors
- **AyuWaree** — идея, постановка задач, тестирование и публикация.
- **Antigravity (Google DeepMind)** — AI-ассистент разработки.
