#include "ayu/report/hq_report.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ayu_settings.h"
#include "ayu/features/archive/hq_archive_policy.h"
#include "ayu/hq_build.h"
#include "ayu/report/hq_report_data.h"
#include "ayu/report/hq_report_native.h"
#include "base/invoke_queued.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "core/version.h"
#include "crl/crl_async.h"
#include "crl/crl_on_main.h"
#include "lang/lang_instance.h"
#include "mainwidget.h"
#include "platform/platform_specific.h"
#include "settings.h"
#include "ui/power_saving.h"
#include "ui/style/style_core_scale.h"
#include "window/section_widget.h"
#include "window/window_controller.h"
#include "window/window_session_controller.h"

#include <QtCore/QCryptographicHash>
#include <QtCore/QDateTime>
#include <QtCore/QDir>
#include <QtCore/QElapsedTimer>
#include <QtCore/QStandardPaths>
#include <QtCore/QStorageInfo>
#include <QtGui/QSessionManager>
#include <condition_variable>
#include <thread>

#ifdef Q_OS_WIN
#include <QtCore/QAbstractNativeEventFilter>
#include <QtGui/QWindow>
#include <windows.h>
#endif // Q_OS_WIN

namespace HqReport {
namespace {

constexpr auto kColdStart = 5000;
constexpr auto kHang = 700;
constexpr auto kNoticeDelay = 3000;

#ifdef Q_OS_WIN
class DisplayObserver final : public QAbstractNativeEventFilter {
public:
	explicit DisplayObserver(Fn<void(bool)> changed)
	: _changed(std::move(changed)) {
		qApp->installNativeEventFilter(this);
		_connection = QObject::connect(qApp, &QGuiApplication::focusWindowChanged,
			[=](QWindow *window) { observe(window); });
		observe(qApp->focusWindow());
	}

	~DisplayObserver() {
		QObject::disconnect(_connection);
		qApp->removeNativeEventFilter(this);
		if (_notification) {
			UnregisterPowerSettingNotification(_notification);
		}
	}

private:
	void observe(QWindow *window) {
		if (!window) {
			return;
		}
		if (_notification) {
			UnregisterPowerSettingNotification(_notification);
		}
		_notification = RegisterPowerSettingNotification(
			reinterpret_cast<HWND>(window->winId()),
			&GUID_CONSOLE_DISPLAY_STATE,
			DEVICE_NOTIFY_WINDOW_HANDLE);
	}

	bool nativeEventFilter(
			const QByteArray &type,
			void *message,
			native_event_filter_result *result) override {
		const auto msg = static_cast<MSG*>(message);
		if (msg->message == WM_POWERBROADCAST && msg->wParam == PBT_POWERSETTINGCHANGE) {
			const auto power = reinterpret_cast<POWERBROADCAST_SETTING*>(msg->lParam);
			if (power && power->PowerSetting == GUID_CONSOLE_DISPLAY_STATE
				&& power->DataLength == sizeof(DWORD)) {
				_changed(power->Data[0] == 0);
			}
		}
		return false;
	}

	Fn<void(bool)> _changed;
	QMetaObject::Connection _connection;
	HPOWERNOTIFY _notification = nullptr;

};
#endif // Q_OS_WIN

QString Screen() {
	const auto window = Core::App().activeWindow();
	if (!window || window->locked()) {
		return u"LockWidget"_q;
	}
	const auto widget = window->widget();
	if (widget->ui_isLayerShown()) {
		return u"LayerStackWidget"_q;
	}
	const auto main = widget->sessionContent();
	if (!main) {
		return u"Intro::Widget"_q;
	} else if (main->chatsSearchOpened()) {
		return u"Dialogs::Widget (search)"_q;
	} else if (const auto chat = main->chatColumn()) {
		return dynamic_cast<Window::SectionWidget*>(chat)
			? u"Window::SectionWidget"_q
			: u"HistoryWidget"_q;
	}
	return u"Dialogs::Widget"_q;
}

class Monitor final : public QObject {
public:
	explicit Monitor(QString path) : directory(std::move(path)) {
		uptime.start();
		const auto now = QDateTime::currentMSecsSinceEpoch();
		records = Load(directory, now);
		const auto previous = BeginRun(directory, { now, QCoreApplication::applicationPid() });
		const auto native = directory + u"/native"_q;
		if (previous.started) {
			auto record = Record{ now, u"Unexpected exit (detected on launch)"_q };
			const auto details = ReadNativeCrash(native);
			// The installer, a power cut or the task manager can also end the app.
			// Only a real trace of a crash is worth a notice.
			_notice = !details.isEmpty();
			if (_notice) {
				record = { QFileInfo(native).lastModified().toMSecsSinceEpoch(), details };
			}
			records.prepend(record);
			Save(directory, records, now);
#ifdef Q_OS_MACOS
			const auto guard = QPointer<Monitor>(this);
			crl::async([=] {
				const auto report = FindIps(
					QDir::homePath() + u"/Library/Logs/DiagnosticReports"_q,
					previous);
				if (report.time) {
					crl::on_main(guard, [=] {
						for (auto &item : guard->records) {
							if (!item.hang && item.time == now) {
								item = report;
								guard->_notice = true;
								Save(guard->directory, guard->records,
									QDateTime::currentMSecsSinceEpoch());
								break;
							}
						}
					});
				}
			});
#endif // Q_OS_MACOS
		}
		InstallHandler(native);
		connect(qApp, &QGuiApplication::commitDataRequest, this, [=] {
			EndRun(directory);
		});
	}

	~Monitor() {
		{
			const auto lock = std::lock_guard(_mutex);
			_stop = true;
		}
		_changed.notify_one();
		if (_worker.joinable()) {
			_worker.join();
		}
		RemoveHandler();
		EndRun(directory);
	}

	void watch() {
#ifdef Q_OS_MACOS
		WatchDisplay(this, crl::guard(this, [=](bool off) { _displayOff = off; }));
#elif defined Q_OS_WIN
		_lifetime.make_state<DisplayObserver>([=](bool off) { _displayOff = off; });
#endif
		rpl::combine(
			Core::App().appDeactivatedValue(),
			Core::App().screenIsLockedValue(),
			Core::App().passcodeLockValue(),
			Platform::ApplicationHiddenValue(),
			_displayOff.value()
		) | rpl::on_next([=](bool inactive, bool locked, bool passcode,
				bool hidden, bool off) {
			const auto active = !(inactive || locked || passcode || hidden || off);
			if (!active) {
				_ready = nullptr;
			}
			{
				const auto lock = std::lock_guard(_mutex);
				_active = active;
				++_generation;
			}
			_changed.notify_one();
		}, _lifetime);
		Core::App().systemSleepEvents() | rpl::on_next([=] {
			const auto lock = std::lock_guard(_mutex);
			++_generation;
		}, _lifetime);
		_worker = std::thread([=] { run(); });
	}

	bool clear() {
		if (!RemoveHistory(directory)) {
			return false;
		}
		_notice = false;
		records.clear();
		return true;
	}

	const QString directory;
	QElapsedTimer uptime;
	QList<Record> records;

private:
	void run() {
		using namespace std::chrono_literals;
		auto lock = std::unique_lock(_mutex);
		while (!_stop) {
			_changed.wait(lock, [&] { return _stop || _active; });
			if (_stop) {
				break;
			}
			const auto generation = _generation;
			const auto sent = uptime.elapsed();
			const auto time = QDateTime::currentMSecsSinceEpoch();
			_pending = true;
			InvokeQueued(this, [=] {
				const auto duration = uptime.elapsed() - sent;
				{
					const auto lock = std::lock_guard(_mutex);
					_pending = false;
					_changed.notify_one();
					if (_generation != generation) {
						return;
					}
				}
				if (sent >= kColdStart && duration >= kHang && !DebuggerAttached()) {
					records.prepend({ time, u"%1 ms, %2"_q.arg(duration).arg(_screen), true });
					Save(directory, records, QDateTime::currentMSecsSinceEpoch());
				}
				_screen = Screen();
				if (_notice) {
					maybeNotify();
				}
			});
			_changed.wait(lock, [&] { return _stop || !_pending; });
			_changed.wait_for(lock, 1s, [&] { return _stop || !_active; });
		}
	}

	void maybeNotify() {
		const auto window = Core::App().activePrimaryWindow();
		const auto main = window ? window->widget()->sessionContent() : nullptr;
		if (!main || !main->isVisible() || window->locked()) {
			_ready = nullptr;
		} else if (_ready != main) {
			_ready = main;
			_visibleSince = uptime.elapsed();
		} else if (uptime.elapsed() - _visibleSince >= kNoticeDelay) {
			_notice = false;
			Notify(main->controller());
		}
	}

	std::thread _worker;
	std::mutex _mutex;
	std::condition_variable _changed;
	bool _active = false;
	bool _pending = false;
	bool _stop = false;
	int _generation = 0;
	bool _notice = false;
	QString _screen = u"MainWindow"_q;
	QPointer<MainWidget> _ready;
	qint64 _visibleSince = 0;
	rpl::variable<bool> _displayOff = false;
	rpl::lifetime _lifetime;

};

std::unique_ptr<Monitor> Current;

} // namespace

void Start() {
	const auto cache = QStandardPaths::writableLocation(QStandardPaths::CacheLocation);
	if (cache.isEmpty()) {
		return;
	}
	const auto key = QCryptographicHash::hash(
		cWorkingDir().toUtf8(), QCryptographicHash::Sha256).toHex().left(16);
	const auto path = cache + u"/reports-"_q + QString::fromLatin1(key);
	if (QDir().mkpath(path)) {
		Current = std::make_unique<Monitor>(path);
	}
}

void Watch() {
	if (Current) {
		Current->watch();
	}
}

void Finish() {
	Current.reset();
}

bool Clear() {
	return !Current || Current->clear();
}

QString Report(not_null<Window::SessionController*> controller) {
	using namespace Ayu::Archive;
	const auto session = &controller->session();
	const auto disk = QStorageInfo(cWorkingDir());
	const auto model = MachineModel();
	const auto &lang = Lang::GetInstance();
	const auto language = lang.isCustom() ? u"custom"_q : lang.id();
	const auto version = QString::fromLatin1(AppVersionStr);
	const auto info = Info{
		.version = version,
		.build = Ayu::kHQBuild,
		.baseVersion = version,
		.system = QSysInfo::prettyProductName(),
		.model = model.isEmpty() ? u"Unavailable"_q : model,
		.architecture = QSysInfo::currentCpuArchitecture(),
		.memory = MemoryInfo(),
		.disk = disk.isReady()
			? u"%1 MiB total, %2 MiB available"_q.arg(disk.bytesTotal() / 1048576)
				.arg(disk.bytesAvailable() / 1048576)
			: u"Unavailable"_q,
		.language = language.isEmpty() ? u"en"_q : Cleaner::Clean(language),
		.scale = style::Scale(),
		.uptime = Current ? Current->uptime.elapsed() / 1000 : 0,
		.ghost = AyuSettings::ghost(session).isGhostModeActive(),
		.archive = CategoryEnabled(session, Category::Personal)
			|| CategoryEnabled(session, Category::Groups)
			|| CategoryEnabled(session, Category::Channels)
			|| CategoryEnabled(session, Category::Bots),
		.assistant = HqAi::Enabled(),
		.proxy = Core::App().settings().proxy().isEnabled(),
		.powerSaving = PowerSaving::On(PowerSaving::kAll),
	};
	if (Current) {
		Current->records = Load(Current->directory, QDateTime::currentMSecsSinceEpoch());
		return Compose(info, Current->records);
	}
	return Compose(info, {});
}

} // namespace HqReport
