#include "ayu/ai/hq_ai_voice.h"

#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_voice_logic.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "base/timer_rpl.h"
#include "calls/calls_instance.h"
#include "core/application.h"
#include "history/view/controls/history_view_voice_record_bar.h"
#include "main/main_session.h"
#include "media/audio/media_audio.h"
#include "media/audio/media_audio_capture.h"
#include "media/player/media_player_instance.h"
#include "platform/platform_specific.h"
#include "speech/speech_catalog.h"
#include "speech/speech_recognizer.h"
#include "speech/speech_settings.h"
#include "speech/speech_store.h"
#include "ui/boxes/confirm_box.h"
#include "ui/text/format_values.h"
#include "window/window_session_controller.h"

#include <QtCore/QEvent>
#include <QtCore/QPointer>
#include <QtCore/QSet>
#include <QtWidgets/QApplication>
#include <QtWidgets/QWidget>

namespace HqAi {
namespace {

constexpr auto kProgressEach = crl::time(500);

// The same choice as the recognizer of the bar makes for itself.
std::optional<Speech::Route> InitialRoute(not_null<Main::Session*> session) {
	const auto &catalog = Core::App().speechCatalog();
	const auto context = Speech::RouteContext{
		.candidates = Speech::KeyboardCandidates(Platform::KeyboardLanguages()),
		.enabled = Speech::EnabledLanguages(),
		.downloaded = [&](const QString &key) { return catalog.store().downloaded(key); },
		.autoDownload = Speech::AutoDownload(session),
	};
	auto route = Speech::StartingRoute(catalog.list(), context);
	if (route && context.enabled.empty()) {
		if (const auto remembered = Speech::RouteFor(catalog.list(), context,
				*route, Speech::RememberedLanguage())) {
			route = remembered;
		}
	}
	return route;
}

int64 DownloadSize(const QString &key) {
	const auto &catalog = Core::App().speechCatalog();
	auto size = int64(0);
	for (const auto &entry : catalog.list().entries) {
		if ((entry.key == key || entry.kind == Speech::EntryKind::Vad
			|| entry.kind == Speech::EntryKind::Paragraphs
			|| entry.kind == Speech::EntryKind::LanguageIdentifier)
			&& !catalog.store().downloaded(entry.key)) {
			size += entry.document.size;
		}
	}
	return size;
}

} // namespace

class Voice::Impl {
public:
	Impl(Voice *owner, Window::SessionController *controller,
		HistoryView::Controls::VoiceRecordBar *bar, QWidget *host);
	[[nodiscard]] VoiceConditions conditions(const std::optional<Speech::Route> &route) const;
	void proceed();
	void ask(const Speech::Route &route);
	void permission();
	void begin(const Speech::Route &route);
	void watch();
	void interrupt();
	void changed();
	void failed(QString text);

	Voice *const owner;
	Window::SessionController *const controller;
	HistoryView::Controls::VoiceRecordBar *const bar;
	QWidget *const host;
	const not_null<Main::Session*> session;
	const crl::time created = crl::now();
	QString key;
	QString downloading;
	QString error;
	QSet<QString> confirmed;
	uint64 generation = 0;
	bool pending = false;
	bool starting = false;
	bool keep = false;
	rpl::event_stream<> updates;
	rpl::event_stream<VoiceText> texts;
	rpl::lifetime recognition;
	rpl::lifetime lifetime;

};

Voice::Impl::Impl(Voice *owner, Window::SessionController *controller,
		HistoryView::Controls::VoiceRecordBar *bar, QWidget *host)
: owner(owner)
, controller(controller)
, bar(bar)
, host(host)
, session(&controller->session()) {
	if (const auto capture = Media::Capture::instance()) {
		capture->check();
	}
	bar->setRecordingCallbacks(nullptr, nullptr, nullptr, [=] {
		return !starting && !owner->ready();
	});
	bar->shownValue() | rpl::on_next([=](bool shown) {
		if (!shown) {
			recognition.destroy();
			downloading = QString();
			keep = false;
		}
		changed();
	}, lifetime);
	bar->recordingStateChanges() | rpl::on_next([=](bool recording) {
		if (recording) {
			error.clear();
			Media::Player::instance()->pause(AudioMsgId::Type::Voice);
			Media::Player::instance()->pause(AudioMsgId::Type::Song);
			// The bar creates its recognizer right after this event.
			InvokeQueued(owner, [=] { watch(); });
		}
		changed();
	}, lifetime);
	bar->sendTextRequests() | rpl::on_next([=](const QString &text) {
		const auto send = !keep;
		bar->dismiss();
		texts.fire({ text, send });
	}, lifetime);
	bar->errors() | rpl::on_next([=](Media::Capture::Error) {
		InvokeQueued(owner, [=] {
			failed(Text("Could not record. Check the microphone.",
				"Не удалось записать. Проверьте микрофон."));
		});
	}, lifetime);

	host->installEventFilter(owner);
	host->window()->installEventFilter(owner);
	rpl::merge(
		Core::App().passcodeLockValue(),
		Core::App().screenIsLockedValue(),
		Platform::ApplicationHiddenValue(),
		Core::App().calls().currentCallValue() | rpl::map([](Calls::Call *call) {
			return call != nullptr;
		}),
		Core::App().calls().currentGroupCallValue() | rpl::map([](Calls::GroupCall *call) {
			return call != nullptr;
		}),
		AyuLock::Changes(session) | rpl::map([] { return true; })
	) | rpl::filter([](bool now) { return now; }) | rpl::on_next([=] {
		interrupt();
	}, lifetime);
}

VoiceConditions Voice::Impl::conditions(const std::optional<Speech::Route> &route) const {
	using Type = Platform::PermissionType;
	using Status = Platform::PermissionStatus;
	const auto permission = Platform::GetPermissionStatus(Type::Microphone);
	auto &calls = Core::App().calls();
	return {
		.available = owner->available() && route,
		.call = calls.currentCall() || calls.currentGroupCall(),
		.recording = Media::Capture::instance() && Media::Capture::instance()->started(),
		.model = route && Core::App().speechCatalog().store().downloaded(route->key),
		.microphone = (permission == Status::Granted),
		.denied = (permission == Status::Denied),
	};
}

void Voice::Impl::changed() {
	updates.fire({});
}

void Voice::Impl::proceed() {
	const auto route = InitialRoute(session);
	auto now = conditions(route);
	now.model |= route && confirmed.contains(route->key);
	pending = false;
	switch (CheckVoice(now)) {
	case VoiceCheck::Unavailable: break;
	case VoiceCheck::Call:
		failed(Text("Stop the call before dictating.", "Завершите звонок перед диктовкой."));
		return;
	case VoiceCheck::Recording:
		failed(Text("Another recording is in progress.", "Уже идёт другая запись."));
		return;
	case VoiceCheck::Download: ask(*route); break;
	case VoiceCheck::Denied:
		failed(Text("Allow the microphone in system settings.",
			"Разрешите микрофон в настройках системы."));
		return;
	case VoiceCheck::Permission: permission(); break;
	case VoiceCheck::Ready: begin(*route); break;
	}
	changed();
}

void Voice::Impl::ask(const Speech::Route &route) {
	pending = true;
	const auto serial = ++generation;
	const auto weak = QPointer<QObject>(owner);
	const auto language = route.bases.empty() ? QString()
		: Speech::LanguageName(route.bases.front());
	controller->show(Ui::MakeConfirmBox({
		.text = Text("Download %1 speech recognition, %2? "
			"Speech is recognized on this computer.",
			"Скачать распознавание языка «%1», %2? "
			"Речь распознаётся на этом компьютере.")
			.arg(language, Ui::FormatSizeText(DownloadSize(route.key))),
		.confirmed = [=, key = route.key](Fn<void()> close) {
			close();
			if (weak && pending && serial == generation) {
				confirmed.insert(key);
				proceed();
			}
		},
		.cancelled = [=](Fn<void()> close) {
			close();
			if (weak && serial == generation) {
				pending = false;
				changed();
			}
		},
		.confirmText = Text("Download", "Скачать"),
	}));
}

void Voice::Impl::permission() {
	using Type = Platform::PermissionType;
	pending = true;
	const auto serial = ++generation;
	Platform::RequestPermission(Type::Microphone, crl::guard(owner,
		[=](Platform::PermissionStatus) {
			if (pending && serial == generation) proceed();
		}));
}

void Voice::Impl::begin(const Speech::Route &route) {
	if (!host->isVisible()) {
		return;
	}
	key = route.key;
	auto &store = Core::App().speechCatalog().store();
	if (!store.downloaded(key)) {
		store.download(session, key, crl::guard(owner, [=](bool ok) {
			if (!ok) {
				failed(Text("Could not download speech recognition.",
					"Не удалось скачать распознавание речи."));
			}
		}));
		if (!error.isEmpty()) return;
	}
	starting = true;
	bar->startRecordingAndLock(false);
	starting = false;
}

void Voice::Impl::watch() {
	recognition.destroy();
	const auto recognizer = bar->recognizer();
	if (!recognizer) {
		failed(Text("Speech recognition is unavailable.", "Распознавание речи недоступно."));
		return;
	}
	const auto &catalog = Core::App().speechCatalog();
	const auto check = [=, &catalog] {
		const auto model = catalog.model(recognizer->language());
		const auto now = recognizer->downloaded() ? QString() : model ? model->key : key;
		if (std::exchange(downloading, now) != now || !now.isEmpty()) {
			changed();
		}
		if (recognizer->state() == Speech::Recognizer::State::Unavailable) {
			InvokeQueued(owner, [=] {
				if (bar->recognizer() == recognizer) {
					failed(Text("Speech recognition is unavailable.",
						"Распознавание речи недоступно."));
				}
			});
		}
	};
	rpl::merge(
		recognizer->updates(),
		base::timer_each(kProgressEach)
	) | rpl::on_next(check, recognition);
	check();
}

void Voice::Impl::interrupt() {
	if (std::exchange(pending, false)) {
		++generation;
		changed();
	}
	if (bar->isHidden()) {
		return;
	}
	const auto recognizer = bar->recognizer();
	if (recognizer && !recognizer->downloaded()) {
		const auto text = bar->liveText();
		bar->dismiss();
		texts.fire({ text });
		return;
	}
	keep = true;
	bar->submitText();
}

void Voice::Impl::failed(QString text) {
	if (error.isEmpty()) {
		error = std::move(text);
	}
	interrupt();
	changed();
}

Voice::Voice(not_null<Window::SessionController*> controller,
		not_null<HistoryView::Controls::VoiceRecordBar*> bar, not_null<QWidget*> host)
: QObject(host)
, _impl(std::make_unique<Impl>(this, controller, bar, host)) {
}

Voice::~Voice() = default;

bool Voice::available() const {
	const auto capture = Media::Capture::instance();
	return capture && capture->available() && Speech::LibraryVersion() > 0
		&& Core::App().speechCatalog().supported(_impl->session);
}

bool Voice::ready() const {
	// The second press of a double click that opened the chat is not for us.
	return !_impl->pending && _impl->bar->isHidden() && _impl->host->isVisible()
		&& crl::now() - _impl->created > QApplication::doubleClickInterval()
		&& CheckVoice(_impl->conditions(InitialRoute(_impl->session))) == VoiceCheck::Ready;
}

QString Voice::status() const {
	if (!_impl->error.isEmpty()) return _impl->error;
	if (_impl->pending) return Text("Waiting for permission", "Жду разрешения");
	if (_impl->downloading.isEmpty()) return {};
	const auto progress = Core::App().speechCatalog().store().progress(_impl->downloading);
	return Text("Downloading speech recognition · %1", "Скачиваю распознавание · %1")
		.arg(progress.total ? QString::number(100 * progress.ready / progress.total) + '%'
			: Ui::FormatSizeText(progress.ready));
}

rpl::producer<> Voice::updates() const {
	return _impl->updates.events();
}

rpl::producer<VoiceText> Voice::texts() const {
	return _impl->texts.events();
}

void Voice::start() {
	if (_impl->pending || !_impl->bar->isHidden()
		|| crl::now() - _impl->created <= QApplication::doubleClickInterval()) {
		return;
	}
	_impl->error.clear();
	_impl->proceed();
}

void Voice::interrupt() {
	_impl->interrupt();
}

void Voice::cancel() {
	++_impl->generation;
	_impl->pending = false;
	_impl->error.clear();
	_impl->bar->hideAnimated();
	_impl->changed();
}

bool Voice::eventFilter(QObject *watched, QEvent *event) {
	if (event->type() == QEvent::Hide || event->type() == QEvent::Close
		|| (event->type() == QEvent::WindowStateChange && _impl->host->window()->isMinimized())) {
		_impl->interrupt();
	}
	return QObject::eventFilter(watched, event);
}

} // namespace HqAi
