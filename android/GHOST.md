# Как устроен режим призрака

Ниже перечислены запросы Telegram for Android 13.4.6, которые режим призрака блокирует, меняет или оставляет без изменений.

Общий хук находится в `ConnectionsManager.sendRequestInternal`. Через него проходят обычный `sendRequest`, `sendRequestSync`, варианты с timestamp и typed-запросы. Поиск исходников не обнаружил прямых вызовов `native_sendRequest` из других Java-классов или Java-обёрток `invoke*`, обходящих этот хук. Переключатели берутся для `currentAccount`. Для типов запросов, не относящихся к ghost mode, хук возвращает управление без чтения настроек.

В таблице приведены строки официальной базы 13.4.6. Добавленные хуки могут сдвигать номера строк в рабочей ветке. Обозначение `MessagesController` относится к `org/telegram/messenger/MessagesController.java`, остальные пути указаны относительно `org/telegram`.

| Запрос или действие | Место создания в официальной базе | Решение | Причина |
| --- | --- | --- | --- |
| `messages.readHistory` | `MessagesController.completeReadTask`, 12752 | Блокируется при `hideRead` | Прочтение личных и обычных групповых сообщений |
| `channels.readHistory` | `MessagesController.completeReadTask`, 12747 | Блокируется при `hideRead` | Прочтение каналов и супергрупп |
| `messages.readDiscussion` | `MessagesController.completeReadTask`, 12729 | Блокируется при `hideRead` | Прочтение обсуждений и тем |
| `messages.readSavedHistory` | `MessagesController.completeReadTask`, 12741 | Блокируется при `hideRead` | Прочтение поддиалогов, включая mono forum |
| `messages.readEncryptedHistory` | `MessagesController.completeReadTask`, 12768 | Блокируется при `hideRead` | Серверное состояние секретного чата |
| `messages.readMessageContents` | `MessagesController.markMessageContentAsRead`, 12590, `markMentionMessageAsRead`, 12615, `markMessageAsRead2`, 12693, `messenger/LocationController.markLiveLoactionsAsRead`, 957 | Блокируется при `hideRead` | Квитанции просмотра содержимого, воспроизведения и геолокации |
| `channels.readMessageContents` | Те же методы `MessagesController`, 12580, 12605, 12684, и `messenger/LocationController`, 950 | Блокируется при `hideRead` | Квитанции содержимого в каналах |
| `messages.readMentions` | `MessagesController.markMentionsAsRead`, 12834 | Блокируется при `hideRead` | Прочтение упоминаний |
| `messages.readReactions` | `MessagesController.markReactionsAsRead`, 19859 | Блокируется при `hideRead` | Прочтение реакций |
| `messages.readPollVotes` | `MessagesController.markPollVotesAsRead`, 19890 | Блокируется при `hideRead` | Прочтение уведомлений об ответах в опросах |
| `messages.getMessagesViews` | `MessagesController.updateTimerProc`, 8723 | `increment` принудительно `false` при `hideRead` | Получение счётчиков сохраняется, просмотр не прибавляется |
| `messages.markDialogUnread` | `MessagesController.markDialogAsUnread`, 15316 | При `unread=true` разрешён, при `false` блокируется с `hideRead` | Пометка непрочитанным не сообщает о прочтении |
| `stories.readStories` | `ui/Stories/StoriesController.markStoryAsRead`, 1345 | Блокируется при `hideStories` | Автор не получает событие просмотра |
| `stories.incrementStoryViews` | `ui/Stories/StoriesController`, 3773 | Блокируется при `hideStories` | Не увеличивается число просмотров истории |
| `account.updateStatus` | `MessagesController.updateTimerProc`, 8660 и 8681 | `offline=true` при `hideOnline` | Пакет online не отправляется. Изменение настройки также сразу отправляет offline |
| `messages.setTyping` | `MessagesController.sendTyping`, 9559, `messenger/BotForumHelper.stopStreaming`, 282, `messenger/voip/VoIPService`, 3320, `ui/EmojiAnimationsOverlay.sendCurrentTaps`, 910 | Блокируется при `hideTyping` для всех action | Покрывает typing, запись, upload progress, выбор стикера, игровые и emoji-действия. Закомментированный вызов VoIP на 3434 не исполняется |
| `messages.setEncryptedTyping` | `MessagesController.sendTyping`, 9612 | Блокируется при `hideTyping` | Typing секретного чата |
| `decryptedMessageActionReadMessages` | `messenger/SecretChatHelper.sendMessagesReadMessage`, 165, и `performSendEncryptedRequest`, 593 | Подавляется до шифрования при `hideRead` | Если старой повторяемой квитанции уже назначен seq, отправляется штатный Noop с сохранением последовательности |
| `feed.readFeed` | `ui/NewsActivity.markVisibleRead`, 1260 | Блокируется при `hideRead` | Состояние прочтения News |
| `messages.reportReadMetrics` | `messenger/FeedReports.Reads.flush`, 166 | Блокируется при `hideRead` | Метрики времени и видимости постов в News и чатах |
| `messages.reportFeedEvents` | `messenger/FeedReports.Env.send`, 365 | Блокируется при `hideRead` | В том числе list_view, open и прочие события просмотра. Локальный успешный ответ удаляет события из outbox без последующей отправки |
| `messages.reportMusicListen` | `messenger/MediaController.MusicListenReporter.report` | Блокируется при `hideRead` | Сообщает, сколько секунд трека прослушано. Чата в запросе нет, поэтому действует общий переключатель, а не правило отдельного чата |
| `messages.reportMessagesDelivery` | `MessagesController.sendReportMessageDeliver`, 23136 | Сознательно разрешён | Подтверждает доставку на устройство, не прочтение пользователем |
| `messages.receivedQueue` | `MessagesController.processUpdates`, 16581 | Сознательно разрешён | Подтверждает получение очереди секретных сообщений и позволяет серверу завершить доставку |
| `msgs_ack` и транспортные подтверждения | Нативный tgnet | Сознательно разрешены | Необходимы для транспорта и не являются квитанциями прочтения |
| `messages.readFeaturedStickers` | `messenger/MediaDataController`, 2484 и 2508 | Сознательно разрешён | Состояние каталога стикеров, не просмотр сообщений |
| `messages.viewSponsoredMessage` | `ui/ChatActivity`, 38525, `ui/NewsAds`, 161, `ui/Adapters/DialogsSearchAdapter`, 2556, `messenger/video/VideoAds`, 875 | Сознательно разрешён | Официальная реклама сохраняется в объёме milestone 1 |
| `messages.getMessageReadParticipants`, `getOutboxReadDate`, `getUnreadMentions`, `getUnreadReactions`, `getUnreadPollVotes`, `getHistory`, `stories.getStoriesViews`, `getStoryViewsList`, `getAllReadPeerStories` | `MessageSeenView`, `ReactedHeaderView`, `MessagePrivateSeenView`, `MessagesController`, `ChatActivity`, классы Stories | Сознательно разрешены | Получают существующее серверное состояние без отправки собственного прочтения |
| `feed.likePost`, `feed.dislikePost`, `messages.sendReaction`, `sendPaidReaction`, `stories.sendReaction` | `FeedReports`, `SendMessagesHelper`, `StarsController`, `StoriesController` | Сознательно разрешены | Явные действия пользователя должны доходить до сервера |

Ручное прочтение через `AyuGhost.markRead` разрешает ровно созданный им запрос для указанного аккаунта. Общего временного разрешения для параллельных квитанций нет. Поддержаны обычные диалоги, каналы, обсуждения, темы, mono forum и серверный readEncryptedHistory секретных чатов. Успешный ответ или реакция при включённых `hideRead` и `readOnAction` также создают явное прочтение. Ошибка отправки не разрешает прочтение. Для секретного ответа используется серверная дата успешной отправки. Story read/view остаются под отдельным переключателем.

Блокируемые запросы получают локальный ответ правильного TL-типа. Синтетические affectedMessages и affectedHistory имеют `pts=-1` и `pts_count=0`, поэтому не создают новую серверную последовательность. Локальное состояние UI остаётся прочитанным как в официальном клиенте.

Сетевые `readTasks` не создаются во время `hideRead`, включая повторную проверку в stageQueue. `NewsActivity` также не создаёт отложенный `readFeed` под ghost. `FeedReports` отбрасывает готовые read metrics до постановки в очередь и при flush. События event/hold отбрасываются до сохранения outbox. Held/timed-событие, захваченное под ghost, сохраняет запрет и после выключения режима. Явные like/dislike остаются разрешены. Это исключает отправку уже подавленных событий после выключения ghost.

Для `FeedTelemetry.Reads` и `ListViews` сохраняется время возобновления отправки. Интервалы, начавшиеся до этой отметки, отбрасываются целиком. Пакеты, уже переданные в нативный транспорт до включения ghost, также не отзываются. Проверка с вошедшим аккаунтом должна охватывать переключение режима на открытом News и в чате.

## Отложенная отправка

Автоматический schedule включается только отдельной настройкой для текущего аккаунта. Текст, медиа, альбомы, inline-результаты, пересылки и отправка game получают задержку примерно 12 секунд. Автоматические запросы узнаются по локальной метке, их дата уточняется перед сериализацией после загрузки файла и при повторной отправке. Явно выбранная дата и режим отправки при появлении адресата online сохраняются.

Секретные чаты исключены из schedule, поскольку Telegram не предоставляет для них серверного планировщика. Welcome-шаблоны, quick replies и ephemeral-сообщения также сохраняют штатный способ отправки, поскольку они используют особые серверные методы и режимы. Повтор существующего сообщения не переводится в новый режим. Если оно уже было автоматически запланировано, локальная метка сохраняется и дата уточняется. Редактирование уже отправленного сообщения, реакции, голоса в опросах, callback-кнопки, story reactions и служебные действия не переводятся в schedule.

Прямые пакеты online подавлены, однако Telegram может выводить активность из явной отправки, реакции или правки. После успешного ответа на такое действие при `hideOnline` клиент посылает `account.updateStatus(offline=true)`. Один таймер для каждого аккаунта объединяет успешные действия в течение 350 мс от первого ответа и не переносит отправку при продолжении серии. Последующее успешное действие создаёт следующий таймер. Поэтому между действием и получением offline-пакета сервером остаётся короткое окно online. Оно включает время выполнения исходного запроса, задержку до 350 мс после его ответа и доставку offline-пакета. При недоступной сети это окно может быть длиннее. Это уменьшение окна, а гарантировать отсутствие краткого online при явных действиях клиент не может. Отложенная отправка сокращает этот эффект для поддерживаемых типов сообщений. Ручное прочтение и read on action сознательно передают факт прочтения.

В `ConnectionsManager.sendRequestInternal` перед сериализацией сохраняется Telegram user ID действия. Общий callback вызывает `AyuGhost.onResponse` до штатного обработчика. Таймер ставится только при ответе без ошибки и повторно проверяет текущий user ID и `hideOnline` при срабатывании. Переключение выбранного аккаунта сохраняет адресата offline-пакета. Выход или повторное использование слота другим пользователем подавляет старый таймер и старые ответы. Изменение master/online отменяет ожидающий таймер. Offline-пакеты не относятся к действиям, поэтому не запускают новый таймер.

| Действия после успешного ответа | Место | Поведение |
| --- | --- | --- |
| `sendMessage`, `sendMedia`, `sendMultiMedia`, `forwardMessage(s)`, `sendInlineBotResult`, `editMessage`, `editInlineBotMessage`, `sendScheduledMessages`, `sendQuickReplyMessages` | `ConnectionsManager.sendRequestInternal` → `AyuGhost.onlineActionUserId/onResponse` | Дополнительный offline при `hideOnline`, включая ответы из уведомлений |
| `sendEncrypted`, `sendEncryptedFile`, `sendEncryptedMultiMedia`, `sendEncryptedService` | Тот же callback | Секретные сообщения и их служебные действия также получают offline. Некоторые служебные пакеты создаются автоматически, их успешные ответы могут вызвать такой же безопасный offline |
| `sendReaction`, `sendPaidReaction`, `sendVote`, `getBotCallbackAnswer`, `startBot`, `sendWebViewResultMessage`, `sendBotRequestedPeer`, `sendScreenshotNotification` | Тот же callback | Offline независимо от настройки read on action |
| Переданные `readHistory`, `readDiscussion`, `readSavedHistory`, `readEncryptedHistory`, `readMessageContents`, `readMentions`, `readReactions`, `readPollVotes`, включая channel-варианты | Тот же callback | Дополнительный offline только для действительно отправленных запросов. Локально подавленные квитанции до callback не доходят |
| Создание/вступление/выход из чата или канала, удаление сообщений/истории, изменение pin и forum topic, начало/принятие/подтверждение звонка, отправка/правка/удаление stories, story reaction/read, News like/dislike | Тот же callback, классификатор `AyuGhostRequests.isOnlineAction` | Offline после успешного действия |
| `account.updateStatus`, запрос истории, загрузка частей медиа, метрики News, delivery/transport acknowledgements | Тот же классификатор | Не создают таймер. Исключено зацикливание на ответах offline и потоковой передаче |

## Фоновые push и действия из уведомлений

Проверены исходники `GcmPushListenerService`, `PushListenerController`, `NotificationsController`, `WearReplyReceiver`, `AutoMessageHeardReceiver`, `PopupReplyReceiver`, `PopupNotificationActivity`, `NotificationDismissReceiver`, `NotificationCallbackReceiver`, а также Java и native части `ConnectionsManager`. Ниже указаны методы и строки рабочей ветки на момент этого аудита.

| Путь | Место | Проверенное поведение и guard |
| --- | --- | --- |
| FCM → обработка Telegram push | `GcmPushListenerService.onMessageReceived` → `PushListenerController.processRemoteMessage`, 92 | Инициализирует приложение и обрабатывает данные в stageQueue. Целевой аккаунт выбирается по пользователю push, неизвестный или неактивированный аккаунт отбрасывается. Открытие Activity и `setAppPaused(false)` в этом пути отсутствуют |
| Получение push → фоновое соединение | `PushListenerController`, 1519–1524 → `ConnectionsManager.onInternalPushReceived`, 996, `resumeNetworkMaybe`, 774 | Запускает KeepAliveJob и native `resumeNetwork(..., true)`. Частичное пробуждение сети не сбрасывает Java pause time и не снимает `mainInterfacePausedStageQueue`. Само получение push не вызывает readHistory/readStories или пакет online |
| Внутренний MTProto push | `jni/tgnet/ConnectionsManager.cpp`, обработка `TL_updatesTooLong` в push-соединении | Будит сеть и вызывает тот же `onInternalPushReceived`. Транспортные подтверждения сохраняются. Java-запросы после пробуждения проходят общий ghost-хук |
| Входящие `READ_HISTORY` и `READ_STORIES` | `PushListenerController`, 381–409 | Это обновления уже существующего серверного состояния. Обновляют локальные сообщения/уведомления и не создают собственную квитанцию прочтения. Например, прочтение в другом клиенте не отменяется ghost mode |
| Push → подтверждение доставки | `PushListenerController`, 1505 → `MessagesController.reportMessageDelivery` | `messages.reportMessagesDelivery` сознательно разрешён и использует аккаунт полученного push. Получение на устройство остаётся подтверждённым, прочтение не отправляется |
| Прямой ответ из системного уведомления и Wear | `NotificationsController`, 5220–5247 → `WearReplyReceiver.onReceive` и `sendMessage`, 73–104 | Receiver требует ненулевой maxId и создаёт `replyToMsgId`. Обычный текстовый запрос содержит `TL_inputReplyToMessage`, поэтому успешный ответ достигает `AyuGhost.onResponse` → точечного `markRead`, если включён read on action. При выключенном read on action обычный `markDialogAsRead` receiver подавляется. Schedule применяется штатным Ayu-хуком отправки |
| Квитанции голосовых при ответе из уведомления | `WearReplyReceiver`, 95–98 → `MessagesStorage.markVoiceMessageContentAsRead`, 15291 | Storage загружает сообщения и вызывает `MessagesController.markMessageContentAsRead`. Создаваемые readMessageContents проходят ghost guard. Само изменение локального `media_unread` не обходит защиту |
| Системная кнопка Mark as read / ACTION_MESSAGE_HEARD | `NotificationsController`, 5623–5633 → `AutoMessageHeardReceiver`, 36–57 | При `hideRead` намеренно действует локально. Обычный `markDialogAsRead` не создаёт network readTask, а readReactions блокируется общим перехватом. Эта кнопка не получает ручной bypass. Явное серверное прочтение при ghost выполняется командой в чате |
| Popup reply | `PopupReplyReceiver` → `NotificationsController.forceShowPopupForReply` → `PopupNotificationActivity.onMessageSend` | При включённом read on action отправляет отдельное подтверждение для исходного уведомления. Иначе при hideRead прочтение остаётся локальным |
| Смахивание обычного или story-уведомления | `NotificationDismissReceiver.onReceive` → `NotificationsController.processIgnoreStories` / `processIgnoreStoryReactions` | Меняет локальные dismissDate либо удаляет локальное уведомление. readHistory и readStories не отправляются |
| Callback-кнопка уведомления | `NotificationCallbackReceiver` → `SendMessagesHelper.sendNotificationCallback` | Явное действие пользователя разрешено. Не получает bypass для чтения и не переводится в schedule |
| Online после foreground/popup | `MessagesController.updateTimerProc`, 8660 и 8681 → `AyuGhost.intercept` | Независимо от источника открытия окна все Java `account.updateStatus` принудительно имеют offline=true при `hideOnline`. Частичное background-пробуждение само по себе не переводит Java-состояние в foreground |
| Native Rust-engine online flag | `ConnectionsManager.cpp.resumeNetwork` → `ConnectionsManagerEngine.cpp.engineSetOnline` → `mtproto-core/session.set_online` | Проверенный флаг меняет интервалы ping/таймаутов транспорта. Дополнительного `account.updateStatus` в этом пути не найдено. Ghost не отключает транспортное соединение |

У старого popup-ответа может отсутствовать `reply_to`. Поэтому подтверждение в этом случае выполняется в момент действия «Отправить» и может предшествовать ответу сервера или ошибке отправки. Для обычных inline-ответов с `reply_to` используется callback успешного запроса.

Фоновая доставка FCM, холодный запуск процесса, уведомления двух аккаунтов, ответ из уведомления и popup, блокировка экрана, реакции и отложенные ответы пока проверены чтением исходников. Доставку FCM и серверные read/online-состояния необходимо проверить на установленной сборке с вошедшими аккаунтами. Наличие фонового MTProto-соединения и FCM-регистрации само по себе не гарантирует доставку при остановке приложения системой, force-stop или ограничениях фоновой работы устройства.

## Проверки

`AyuOfflineDebouncerTest` проверяет объединение серии без переноса первого таймера, независимость аккаунтов, отказ после ошибки, отключение режима, повторное использование слота и отмену уже переданного scheduler-у callback. Расширенный `AyuGhostRequestsTest` проверяет классификацию успешных действий, секретные отправки, переданные read и отсутствие цикла на offline/фоновых пакетах. Эти тесты не измеряют окно online на сервере.

`AyuGhostPolicyTest` проверяет независимые переключатели, выключенный ghost, посторонние запросы, сохранение явной даты и исключение secret chats. `AyuGhostRequestsTest` проверяет реальные классы TL для всех групп, delivery-only, типы локальных ответов и обновление даты пяти типов отправки. Сетевое поведение требует двух вошедших аккаунтов. Отдельно нужны проверки историй, News, тем, секретных чатов и долгой загрузки при автоматическом schedule.

Ghost-порт не добавляет URL, хостов, аналитики или сервисов синхронизации.

## Истории в 74600

Кнопка в шапке меняет режим текущего просмотра. Включённое скрытие действует на всех авторов до закрытия, выключенное только на автора, у которого нажата кнопка. Остальные авторы следуют своим правилам. Долгое нажатие на круг позволяет открыть историю с уже включённым скрытием. Закрытие освобождает временный режим. Реакции и ответы видны автору. Присутствие участника видеочата или прямого эфира на сервере не контролируется квитанциями историй.

Клиент хранит скрытые ID по владельцу аккаунта и автору. После первого пропуска для этого автора вместо накопительной квитанции `readStories` отправляется отдельный `incrementStoryViews` для новых видимых историй. Перед отправкой исключаются сохранённые ID и проверяется владелец слота. Это может оставить истории непрочитанными на других устройствах. Очистка данных приложения удаляет локальный список. Квитанции, уже принятые сервером до включения режима, отозвать нельзя.

## Отдельные чаты в 74600

«Режим призрака здесь» объединяет отправку отметок чтения, прослушивания, набора и просмотров историй. «Включён» запрещает их, «Выключен» разрешает независимо от общего переключателя. «По умолчанию» снимает три отдельных правила. Прежние READ и TYPING не переписываются. Если они отличаются от правила историй, интерфейс показывает «Настроено отдельно». В «Подробнее» значения «Никогда» и «Всегда» относятся к отправке. Настройка хранения сообщений остаётся отдельной.

• Настройки хранятся по ID владельца Telegram. При отправке отложенного запроса проверяется владелец слота. Переключение выбранного аккаунта само по себе не меняет адресата. Команды уведомлений проходят через обычное чтение диалога. Явное действие HQGram «Отметить прочитанным» сохраняет отдельное одноразовое разрешение.
• Темы форума наследуют группу. У связанной группы обсуждений собственный ID. Для монофорума используется ID диалога, у readSavedHistory приоритет у parent_peer. Секретный чат использует свой зашифрованный dialog ID, обычный чат собеседника и его истории используют ID пользователя. При получении migrated_to правила группы переносятся в супергруппу, уже заданные правила новой группы сохраняются.
• Временно выбранный режим открытого просмотрщика имеет приоритет над правилом автора. Без него применяется правило автора, затем общее. Онлайн-статус Telegram остаётся общим. Значок в заголовке занимает свободное место слева от имени и уступает его замку шифрования и значку проверки бота.

## Закрытые чаты

Код-пароль приложения защищает доступ только в HQGram на этом устройстве. Сервер, официальный Telegram и другие устройства видят сообщения как прежде. Блокировка действует на весь форум. В закрытом чате клиент пропускает отметки о чтении, в том числе из уведомлений, отложенных задач, упоминаний и реакций. После открытия действуют обычные правила режима призрака. Звонки не меняются.

## Постоянно печатает

В меню HQGram чата можно явно показывать набор текста, запись голосового, запись кружка или выбор стикера. Только это действие проходит через скрытие набора для выбранного чата. Оно видно в заголовке. Обычные события набора для этого чата на время действия пропускаются. Выберите 15 минут, час или до выключения. В настройках HQGram можно остановить один чат или все три. После завершения процесса действие прекращается.
