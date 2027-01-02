# HQGram 13.5.0 for Android

This arm64 build installs as `com.hqgram.messenger`. Telegram for Android supplies the UI, including the tablet layout and News feed. See [NOTICE](NOTICE) for the source revisions.

## Build on macOS

Clone https://github.com/qwertyhq/HQGram, run `git submodule update --init --recursive android` and work in the `android` folder; `../keys` below is then `HQGram/keys`, which git ignores. The build uses JDK 17, Android SDK 36, Build Tools 36.0.0, CMake 3.22.1 and NDK 27.2.12479018. The two test262 suites are unnecessary. No native prebuild scripts are needed.

Keep the signing keystore at `../keys/hqgram.p12` (alias `hqgram`). Supply its password as `HQGRAM_STORE_PASSWORD` in the ignored root `local.properties`. Keep that file and the signing key private. Set `sdk.dir=/opt/homebrew/share/android-commandlinetools`. Supply both `TELEGRAM_APP_ID` and `TELEGRAM_APP_HASH` there to use your own Telegram API credentials. With either missing the build warns and uses the original upstream pair.

```sh
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
export CMAKE_BUILD_PARALLEL_LEVEL=8
nice -n 10 ./gradlew -I gradle/hqgram.init.gradle --no-parallel --max-workers=8 \
  -Pandroid.builder.sdkDownload=false \
  :TMessagesProj:testDebugUnitTest \
  :TMessagesProj_App:assembleAfatRelease
```

The release APK is written to `TMessagesProj_App/build/outputs/apk/afat/release/HQGram.apk`. The HQ artwork for the launcher, splash screen, intro and notifications lives in `TMessagesProj/src/main/res`.

FCM is optional. Only the matching Android client from `../keys/google-services.json` is read. If the file exists but lacks a com.hqgram.messenger client, configuration fails. The build never searches source sets for Firebase configuration. The Google Services plugin is absent. Omit the external file or add `-Payu.disableFcm` to build without FCM. No service-account key belongs in this project.

The init script skips the unused Media3 instrumentation-test CMake target that would otherwise request a second NDK. Telegram builds its own FFmpeg JNI. A shared Ninja job pool limits concurrent native compiles and links to eight.

## Use

In Settings → HQGram, configure ghost mode for the active account. The master switch starts off. Its first four options start on. Read on reply or reaction and delayed sending are opt-in. The chat overflow menu toggles ghost mode, marks a chat read on Telegram and opens saved deletions. Open the message menu for earlier revisions. See [the request audit](GHOST.md) for exceptions.

Deleted messages and revisions are saved by default. Local copies can persist after someone deletes a message. The separate Room database and attachment directory are private to the application, indexed by Telegram user ID, and remain on the device when saving is switched off. Copies can include expiring messages and decoded attachments from the local cache. The archive has no separate encryption layer or automatic expiry. It consumes additional storage. Only data received locally can be preserved. Media that was never downloaded may no longer be available. Deleting messages, clearing history, deleting a chat or leaving it here removes the corresponding local history. Deletions on another device arrive as server updates and are archived like another participant’s deletion when saving is enabled. A failed request follows Telegram’s optimistic local removal, but grants no permission for later updates.

Use Delete permanently on a marked message or selection to erase the local copies and their revisions. The deleted messages viewer also offers Clear for this chat across all topics. HQGram settings show media bytes plus an estimate of the account’s share of the Room database and journals, and offer Clear archive for that account. These actions require confirmation. Telegram’s separate cache and other snapshots can still retain shared media. SQLite may reuse freed pages internally. Uninstalling or clearing app data removes the archive. Future schema changes require a Room migration. Do not enable destructive fallback.

## Service limitations

The personal Firebase project is used for Cloud Messaging. The background connection and notification service default to on until the first token is received, then both stay off across launches. A process frozen by Android with that connection open would get its pushes late. Explicit choices in Notifications are preserved. Without a token or Google Play Services the app relies on its own connection. With the app stopped, force-closed or restricted by Android battery management, incoming messages and calls may not alert until the connection resumes. Firebase-based verification, Google sign-in, Google Maps tiles, official passkeys and Play billing are unavailable. Telegram determines login methods and may require a code in another active client. No new hosts or URLs are hardcoded. Messaging uses Google’s standard FCM and Firebase Installations services. No analytics, synchronization or update service was added.

Message filters, forwarding from protected chats, sponsored message suppression and local display options are in Settings → HQGram. The archive uses official Telegram message cells and media viewers.

## Accounts, updates and archive

Up to 16 independent local accounts are supported. Before moving to a client with fewer slots, sign out of slots 4–15 and select a supported one. The archive uses Room schema 3, which has no downgrade migration.

HQGram settings include daily GitHub release checks and a manual check. Downloads start only on a tap. The installer receives a private cache URI after validation of digest, package, version and signing certificates. The update window shows the common and Android sections of the release notes. The update source is the public qwertyhq/HQGram releases API. There is no Telegram update RPC.

The archive stores lowercase Unicode text and sender IDs for search. The backup format HQB v1 uses the system document picker. Optional encryption uses Tink Streaming AEAD with AES-256-GCM and HKDF, a fresh salt and PBKDF2-HMAC-SHA1 with 650000 iterations for API 23 compatibility. Plain exports expose messages and attachments. Import requires the same Telegram user ID. Incomplete database writes roll back and committed attachment moves resume on startup. Files above 4 GiB, transfers above 64 GiB, more than one million rows or 100000 files are rejected. Archive-initiated downloads default to cached files only.

Filters include a local hidden sender list and optional blocked-user filtering. Appearance includes confirmation for voice, round video, sticker and GIF sends and the profile ID format. See [GHOST.md](GHOST.md) for per-chat rules and story view privacy.

## Notes for contributors

TelegramBuildAppPlugin converts own strings into `assets/localization_*.bin`, and regular `values-ru` resources are not packaged. Keep own strings in `strings.xml` or in files matching `ayu_*.xml`, otherwise the application shows them in English.

The launcher offers eight HQGram icon styles. If a selected alias no longer exists, the default icon returns on `MY_PACKAGE_REPLACED` without opening the application.

## Locked chats

Use HQGram in the chat menu, the profile menu or the chat list selection menu to lock a chat with the Telegram app passcode. Settings → HQGram → Locked chats controls the list and the time before relocking. Backgrounding the app revokes access. This setting only hides chats in HQGram on this device. It does not change Telegram storage or access from other clients. Turning off the app passcode clears locks for all accounts.

Locked chats keep their name, avatar and unread count in the chat list. Notifications omit identifying details. Archive backups skip closed chats and the files only they use. Storage Usage keeps a closed chat's row and sizes and does not list its files. Recent files, stickers and GIFs carry no source chat, so they stay visible while a chat is closed.

## App updates

The update sheet, tab bar, settings and quiet update notification share the download state. A completed APK is verified again after restart and before each installation attempt. Cancelling Android’s installer keeps the Install action available. Denying notifications leaves the in-app controls available.

### Экспорт переписки

В меню чата или профиля выберите «Экспорт переписки», даты, формат и вложения. В выбранной папке появится ZIP. Распакуйте его и откройте messages.html без подключения к сети или используйте result.json. Архив содержит обычные файлы, доступ к ним уже не защищает код приложения. Для запросов takeout использован код exteraGram © 2022–2026 (GPLv3+, [исходный проект](https://github.com/exteraSquad/exteraGram)).

### Голосовое из файла

В «Музыке» или «Файлах» выберите одну запись и удерживайте кнопку отправки. Пункт «Отправить как голосовое» есть и в меню полученной записи. При отправке одной записи через «Поделиться» в один чат можно выбрать оригинал или голосовое. Длина записи — до часа. Перед отправкой можно прослушать результат.

### Граффити

В меню вложений откройте «Граффити». Под холстом находятся палитра и прокручиваемая строка кистей с регулировкой толщины. Шахматный фон обозначает прозрачность. Стикер сохраняет прозрачность, а у картинки фон белый.

### Автосмена

В настройках HQGram откройте «Автосмена». Для «О себе» и эмодзи-статуса можно выбрать разные режимы. Для статусов нужен Premium.

- **По кругу.** Задайте каждому варианту своё время от 30 минут до 7 дней. Варианты сменяют друг друга по порядку или случайно.
- **По расписанию.** Укажите дни недели, начало и конец по местному времени телефона. Например, с понедельника по пятницу с 09:00 до 18:00 показывайте «Работаю». Ночной период относится ко дню начала, одинаковое время начала и конца означает сутки. Если периоды пересекаются, действует верхняя запись. В остальное время видно ваше обычное значение.

Нажмите на запись, чтобы изменить её, переместить или удалить. Можно добавить до 30 записей, в том числе повторить текст или эмодзи для другого времени. При смене режима список сохраняется. Записи без времени пропускаются в расписании.

Если вручную изменить обычное значение между периодами, HQGram запомнит его. Если изменить активную запись прямо в профиле, автосмена остановится. При выключении или удалении последней записи вернётся обычное значение.

Включайте автосмену только на одном устройстве, иначе они будут менять значения друг за другом. В фоне возможна задержка на несколько минут.

### Новости

В «Оформлении и функциях» можно выключить вкладку «Новости». Удержание самой вкладки открывает меню с настройками и командой скрытия. При скрытии на её место в наборе вкладок возвращаются контакты. Ссылка tg://news открывает ленту отдельным экраном, если она доступна аккаунту.

### Сейчас в сети

В «Оформлении и функциях» включите «Сейчас в сети». Под заголовком чатов появится число людей с действующим статусом онлайн среди контактов и личных чатов. Нажмите на число, чтобы открыть список по имени. Данные берутся из уже полученных статусов Telegram. Скрытое время посещения не считается статусом онлайн.

### ИИ-помощник

Подключите свою подписку ChatGPT в настройках HQGram. Меню чата открывает обзор, дела и даты, вопросы по переписке и черновики ответов. В меню списка чатов можно выбрать непрочитанные чаты для общего обзора. По вашему запросу в OpenAI уходят имена, время и текст сообщений. Фото уходит, только если вы нажали на нём «Объяснить» и подтвердили. Другие файлы и номера телефонов из профилей не отправляются.

В меню сообщения откройте «ИИ-помощник», чтобы объяснить текст, подготовить ответ в своём стиле или проверить сообщение на признаки обмана. При проверке в OpenAI также уходят адреса ссылок и отметка о наличии отправителя в контактах. Свои команды для чатов и сообщений можно добавить в настройках помощника. Кнопка «Напомнить» в «Делах и датах» создаёт напоминание в «Избранном» после подтверждения времени.

Значок в шапке списка чатов открывает разговор с помощником. Можно написать просьбу своими словами, прикрепить до пяти чатов, разрешить поиск и посмотреть, какие сообщения учтены в ответе. Поиск и чтение не меняют отметку о прочтении. Последние 20 разговоров хранятся на устройстве отдельно для каждого аккаунта Telegram.

[Как пользоваться помощником и управлять разрешениями](docs/hqgram-ai.md)
