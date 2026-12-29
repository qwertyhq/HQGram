#pragma once

#include "ayu/hq_lang.h"

namespace Ayu {

inline QString UpdateDailyText() {
	return UseRussian()
		? u"Проверять обновления раз в сутки"_q
		: u"Check for updates daily"_q;
}

inline QString UpdateCheckText() {
	return UseRussian() ? u"Проверить обновления"_q : u"Check for updates"_q;
}

inline QString UpdateErrorText() {
	return UseRussian()
		? u"Не удалось загрузить или проверить обновление. Повторите позже."_q
		: u"Could not download or verify the update. Try again later."_q;
}

inline QString UpdateOfferText(int build, const QString &size) {
	return (UseRussian()
		? u"Доступна сборка HQGram %1 (%2). Скачать обновление?"_q
		: u"HQGram build %1 (%2) is available. Download the update?"_q
		).arg(build).arg(size);
}

inline QString UpdateChangesText() {
	return UseRussian() ? u"Что нового"_q : u"What’s new"_q;
}

inline QString UpdatePasswordText() {
	return UseRussian()
		? u"Система попросит пароль, чтобы поставить обновление."_q
		: u"The system will ask for a password to install the update."_q;
}

inline QString UpdateNoAgentText() {
	return UseRussian()
		? u"Система не показала запрос пароля. Открыть страницу загрузки?"_q
		: u"The system could not show the password prompt. Open the download page?"_q;
}

inline QString UpdatePackageBusyText() {
	return UseRussian()
		? u"Сейчас ставятся другие программы. Повторите через минуту."_q
		: u"Other software is being installed. Try again in a minute."_q;
}

inline QString UpdateInstalledText() {
	return UseRussian()
		? u"Обновление установлено. Перезапустите HQGram, когда закончите."_q
		: u"The update is installed. Restart HQGram when you’re finished."_q;
}

inline QString UpdateInstalledShortText() {
	return UseRussian() ? u"Перезапустите HQGram"_q : u"Restart HQGram"_q;
}

inline QString UpdateRestartNowText() {
	return UseRussian()
		? u"Обновление установлено. Перезапустить HQGram?"_q
		: u"The update is installed. Restart HQGram?"_q;
}

inline QString UpdateInstallingText() {
	return UseRussian() ? u"Устанавливаем"_q : u"Installing"_q;
}

inline QString UpdateInstallButtonText() {
	return UseRussian() ? u"Обновить"_q : u"Update"_q;
}

inline QString UpdateRestartText() {
	return UseRussian()
		? u"Обновление скачано. HQGram перезапустится и установит его."_q
		: u"Update downloaded. HQGram will restart to install it."_q;
}

inline QString UpdateRestartButtonText() {
	return UseRussian() ? u"Перезапустить и обновить"_q : u"Restart and update"_q;
}

inline QString UpdateLaterText() {
	return UseRussian() ? u"Позже"_q : u"Later"_q;
}

inline QString UpdateAvailableText() {
	return UseRussian() ? u"Доступно обновление"_q : u"Update available"_q;
}

inline QString UpdateReadyText() {
	return UseRussian() ? u"Готово к установке"_q : u"Ready to install"_q;
}

inline QString UpdateVerifyingText() {
	return UseRussian() ? u"Проверяем"_q : u"Verifying"_q;
}

inline QString UpdatePercentText(int percent) {
	return (UseRussian() ? u"Скачиваем %1%"_q : u"Downloading %1%"_q).arg(percent);
}

inline QString UpdateVerifyErrorText() {
	return UseRussian() ? u"Файл не прошёл проверку."_q : u"File verification failed."_q;
}

inline QString UpdateSaveErrorText() {
	return UseRussian() ? u"Не удалось сохранить файл."_q : u"Could not save the file."_q;
}

inline QString UpdateNetworkErrorText() {
	return UseRussian() ? u"Не удалось получить обновление."_q : u"Could not fetch the update."_q;
}

inline QString UpdateTitleText() {
	return UseRussian() ? u"Обновление HQGram"_q : u"HQGram update"_q;
}

inline QString UpdateCheckingText() {
	return UseRussian()
		? u"Проверяем, есть ли новая версия…"_q
		: u"Checking for a new version…"_q;
}

inline QString UpdateDownloadingText(
		int percent,
		const QString &ready,
		const QString &total) {
	return (UseRussian()
		? u"Скачиваем обновление: %1%\n%2 из %3"_q
		: u"Downloading the update: %1%\n%2 of %3"_q
		).arg(percent).arg(ready, total);
}

inline QString UpdatePreparingText() {
	return UseRussian()
		? u"Проверяем файл и готовим установку…\nHQGram закроется и откроется сам."_q
		: u"Verifying the file and preparing to install…\nHQGram will close and open again."_q;
}

inline QString UpdateHideText() {
	return UseRussian() ? u"Скрыть"_q : u"Hide"_q;
}

inline QString UpdateCancelText() {
	return UseRussian() ? u"Отменить"_q : u"Cancel"_q;
}

inline QString UpdateDoneText(int build) {
	return (UseRussian()
		? u"HQGram обновлён до сборки %1"_q
		: u"HQGram was updated to build %1"_q).arg(build);
}

inline QString UpdateNotInstalledText() {
	return UseRussian()
		? u"Обновление не установилось, осталась прежняя версия. Чаты и настройки на месте."_q
		: u"The update was not installed, the previous version is still here. Your chats and settings are safe."_q;
}

inline QString UpdateRetryText() {
	return UseRussian() ? u"Повторить"_q : u"Try again"_q;
}

inline QString UpdateActiveText() {
	return UseRussian()
		? u"Завершите звонок, отправку, скачивание или экспорт и повторите обновление."_q
		: u"Finish your call, upload, download or export and try the update again."_q;
}

inline QString UpdateCurrentText() {
	return UseRussian() ? u"Обновлений нет"_q : u"HQGram is up to date"_q;
}

inline QString UpdateSecondInstanceText() {
	return UseRussian()
		? u"Закройте вторую копию HQGram и повторите обновление."_q
		: u"Close the other instance of HQGram and try updating again."_q;
}

inline QString UpdateReadOnlyText() {
#ifdef Q_OS_WIN
	return UseRussian()
		? u"Эта копия HQGram не установлена через установщик. Открыть страницу релиза?"_q
		: u"This copy of HQGram was not installed with Setup. Open the release page?"_q;
#elif defined HQGRAM_PORTABLE_LINUX
	return UseRussian()
		? u"Нет прав на запись в папку HQGram. Открыть страницу загрузки?"_q
		: u"HQGram cannot write to its folder. Open the download page?"_q;
#else
	return UseRussian()
		? u"Приложение запущено с образа или из папки без права записи. Перенесите HQGram в «Программы». Открыть страницу релиза?"_q
		: u"HQGram is running from a disk image or a read-only location. Move it to Applications. Open the release page?"_q;
#endif // Q_OS_WIN
}

} // namespace Ayu
