// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026

#include "ayu/features/streamer_mode/streamer_mode.h"

#include "ayu/features/streamer_mode/platform/platform_streamer_mode.h"
#include "core/application.h"
#include "window/window_controller.h"

#include <QtCore/QEvent>
#include <QtCore/QPointer>
#include <QtCore/QVariant>
#include <QtWidgets/QApplication>
#include <QtWidgets/QWidget>

namespace AyuFeatures::StreamerMode {

namespace {

constexpr auto kHiddenProperty = "AyuStreamerModeHidden";
constexpr auto kProtectedProperty = "HqSecretChatProtected";

[[nodiscard]] bool IsWindowCaptureExcluded(not_null<QWidget*> widget) {
	return widget->property(kHiddenProperty).toBool();
}

void SetWindowCaptureExcluded(QWidget *widget, bool excluded) {
	const auto window = widget->window();
	if (!window->property(kProtectedProperty).toBool()) {
		Platform::SetWindowCaptureExcluded(window, excluded);
	}
	window->setProperty(kHiddenProperty, excluded);
}

// Exists only while the mode is on. Hides the windows that are shown later:
// panels, tooltips and separate windows do not ask for it themselves. The
// event comes when the native window is already created, but not visible yet.
class ShownWindowsFilter final : public QObject {
public:
	using QObject::QObject;

protected:
	bool eventFilter(QObject *object, QEvent *event) override {
		const auto type = event->type();
		if ((type == QEvent::Show || type == QEvent::WinIdChange)
			&& object->isWidgetType()) {
			const auto widget = static_cast<QWidget*>(object);
			if (widget->isWindow() && widget->internalWinId()) {
				SetWindowCaptureExcluded(widget, true);
			}
		}
		return QObject::eventFilter(object, event);
	}

};

QPointer<ShownWindowsFilter> WindowsFilter;

void SetWindowsFilterEnabled(bool enabled) {
	if (!enabled) {
		delete WindowsFilter.data();
	} else if (!WindowsFilter) {
		WindowsFilter = new ShownWindowsFilter(qApp);
		qApp->installEventFilter(WindowsFilter.data());
	}
}

} // namespace

bool updateProtection(QWidget *window, bool enabled) {
	window->setProperty(kProtectedProperty, enabled);
	return enabled || IsWindowCaptureExcluded(window);
}

void apply(bool enabled) {
	SetWindowsFilterEnabled(enabled);
	Core::App().enumerateWindows([=](not_null<Window::Controller*> window) {
		SetWindowCaptureExcluded(window->widget(), enabled);
	});
	for (const auto widget : QApplication::topLevelWidgets()) {
		if (!widget->windowHandle()) {
			continue;
		}
		if (enabled) {
			if (!widget->isHidden()
				&& !IsWindowCaptureExcluded(widget)) {
				SetWindowCaptureExcluded(widget, true);
			}
		} else if (IsWindowCaptureExcluded(widget)) {
			SetWindowCaptureExcluded(widget, false);
		}
	}
}

void hideWidgetWindow(QWidget *widget) {
	// At the start apply() is not called if the mode is already on.
	SetWindowsFilterEnabled(true);
	SetWindowCaptureExcluded(widget, true);
}

void showWidgetWindow(QWidget *widget) {
	SetWindowCaptureExcluded(widget, false);
}

} // namespace AyuFeatures::StreamerMode
