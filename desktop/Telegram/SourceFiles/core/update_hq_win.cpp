#include "core/update_hq_install.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QDir>
#include <QtCore/QElapsedTimer>
#include <QtCore/QFileInfo>
#include <QtCore/QProcess>
#include <QtCore/QRegularExpression>
#include <QtCore/QSettings>
#include <QtCore/QTimer>
#include <QtCore/QUuid>
#include <memory>

#ifdef Q_OS_WIN
#include "settings.h"
#include <windows.h>
#endif // Q_OS_WIN

namespace Core {
namespace {

QString RegisteredDirectory(
		const QString &executable,
		const QString &location,
		const QString &uninstallString) {
	const auto root = QFileInfo(location).canonicalFilePath();
	if (root.isEmpty() || uninstallString.isEmpty()) {
		return {};
	}
	const auto installed = QFileInfo(QDir(root).filePath(
		QLatin1StringView("HQGram.exe"))).canonicalFilePath();
	const auto current = QFileInfo(executable).canonicalFilePath();
	if (installed.isEmpty()
		|| current.compare(installed, Qt::CaseInsensitive) != 0) {
		return {};
	}
	auto uninstall = uninstallString;
	if (uninstall.startsWith('"') && uninstall.endsWith('"')) {
		uninstall = uninstall.mid(1, uninstall.size() - 2);
	}
	const auto file = QFileInfo(uninstall);
	static const auto pattern = QRegularExpression(
		QString::fromLatin1("\\Aunins[0-9]+\\.exe\\z"),
		QRegularExpression::CaseInsensitiveOption);
	return file.isFile()
		&& !file.isSymLink()
		&& pattern.match(file.fileName()).hasMatch()
		&& file.canonicalPath().compare(root, Qt::CaseInsensitive) == 0
		? root
		: QString();
}

QString InstalledDirectory() {
#ifdef Q_OS_WIN
	const auto registry = QSettings(QString::fromLatin1(
		"HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\CurrentVersion"
		"\\Uninstall\\{839D2624-7558-4603-A457-3AA69A5407D5}_is1"),
		QSettings::Registry64Format);
	return RegisteredDirectory(
		QCoreApplication::applicationFilePath(),
		registry.value(QLatin1StringView("InstallLocation")).toString(),
		registry.value(QLatin1StringView("UninstallString")).toString());
#else
	return {};
#endif // Q_OS_WIN
}

QStringList InstallerArguments(
		const QString &directory,
		const QString &workdir,
		qint64 pid,
		bool many = false,
		const QString &readyEvent = {},
		const QString &cancelEvent = {}) {
	auto result = QStringList{
		QString::fromLatin1("/SILENT"),
		QString::fromLatin1("/SP-"),
		QString::fromLatin1("/SUPPRESSMSGBOXES"),
		QString::fromLatin1("/NOCANCEL"),
		QString::fromLatin1("/NORESTART"),
		QString::fromLatin1("/HQRESTART=1"),
		QString::fromLatin1("/HQWAITPID=%1").arg(pid),
		QString::fromLatin1("/HQWORKDIR=") + QDir::toNativeSeparators(workdir),
		QString::fromLatin1("/DIR=") + QDir::toNativeSeparators(directory),
	};
	if (many) {
		result.push_back(QString::fromLatin1("/HQMANY=1"));
	}
	if (!readyEvent.isEmpty()) {
		result.push_back(QString::fromLatin1("/HQREADY=") + readyEvent);
	}
	if (!cancelEvent.isEmpty()) {
		result.push_back(QString::fromLatin1("/HQCANCEL=") + cancelEvent);
	}
	return result;
}

#ifdef Q_OS_WIN
struct WindowsUpdate {
	HANDLE ready = nullptr;
	HANDLE cancel = nullptr;
	QTimer *timer = nullptr;
	QElapsedTimer elapsed;
	Fn<void(bool)> done;

	~WindowsUpdate() {
		if (ready) {
			CloseHandle(ready);
		}
		if (cancel) {
			CloseHandle(cancel);
		}
	}

};

std::shared_ptr<WindowsUpdate> ActiveUpdate;

void FinishUpdate(bool ready) {
	const auto state = ActiveUpdate;
	if (state->timer) {
		state->timer->stop();
		state->timer->deleteLater();
		state->timer = nullptr;
	}
	if (!ready && state->cancel) {
		SetEvent(state->cancel);
	}
	const auto done = std::move(state->done);
	if (!ready) {
		ActiveUpdate.reset();
	}
	done(ready);
}
#endif // Q_OS_WIN

} // namespace

bool HQCanInstall() {
	return !InstalledDirectory().isEmpty();
}

#ifdef Q_OS_WIN
void HQPrepareWindows(const QString &path, Fn<void(bool)> done) {
	const auto directory = InstalledDirectory();
	if (ActiveUpdate || directory.isEmpty() || !QFileInfo(path).isFile()) {
		done(false);
		return;
	}
	const auto token = QUuid::createUuid().toString(QUuid::WithoutBraces);
	const auto readyName = QString::fromLatin1("Local\\HQGramUpdate-") + token;
	const auto cancelName = QString::fromLatin1("Local\\HQGramCancel-") + token;
	const auto state = ActiveUpdate = std::make_shared<WindowsUpdate>();
	state->done = std::move(done);
	state->ready = CreateEventW(
		nullptr,
		TRUE,
		FALSE,
		reinterpret_cast<LPCWSTR>(readyName.utf16()));
	state->cancel = CreateEventW(
		nullptr,
		TRUE,
		FALSE,
		reinterpret_cast<LPCWSTR>(cancelName.utf16()));
	if (!state->ready || !state->cancel) {
		FinishUpdate(false);
		return;
	}
	const auto launched = QProcess::startDetached(
		path,
		InstallerArguments(
			directory,
			cWorkingDir(),
			QCoreApplication::applicationPid(),
			QCoreApplication::arguments().contains(QString::fromLatin1("-many")),
			readyName,
			cancelName),
		directory);
	if (!launched) {
		FinishUpdate(false);
		return;
	}
	state->elapsed.start();
	state->timer = new QTimer(QCoreApplication::instance());
	QObject::connect(state->timer, &QTimer::timeout, state->timer, [state] {
		const auto ready = WaitForSingleObject(state->ready, 0) == WAIT_OBJECT_0;
		if (ready || state->elapsed.elapsed() >= 30000) {
			FinishUpdate(ready);
		}
	});
	state->timer->start(100);
}

void HQCancelWindows() {
	const auto state = ActiveUpdate;
	if (!state) {
		return;
	} else if (state->done) {
		FinishUpdate(false);
		return;
	}
	SetEvent(state->cancel);
	ActiveUpdate.reset();
}
#endif // Q_OS_WIN

} // namespace Core
