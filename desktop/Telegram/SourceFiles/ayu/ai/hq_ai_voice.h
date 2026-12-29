#pragma once

#include "base/basic_types.h"
#include "rpl/producer.h"

#include <QtCore/QObject>
#include <QtCore/QString>
#include <memory>

namespace HistoryView::Controls { class VoiceRecordBar; }
namespace Window { class SessionController; }
class QWidget;

namespace HqAi {

struct VoiceText {
	QString text;
	bool send = false; // Otherwise it stays in the field.
};

// The checks before the native recording bar and all that interrupts it.
class Voice final : public QObject {
public:
	Voice(not_null<Window::SessionController*> controller,
		not_null<HistoryView::Controls::VoiceRecordBar*> bar,
		not_null<QWidget*> host);
	~Voice();

	[[nodiscard]] bool available() const;
	// There is nothing to ask, the recording may begin right now.
	[[nodiscard]] bool ready() const;
	[[nodiscard]] QString status() const;
	[[nodiscard]] rpl::producer<> updates() const;
	[[nodiscard]] rpl::producer<VoiceText> texts() const;
	void start();
	// Releases the microphone, the words heard so far go to the field.
	void interrupt();
	// Drops the words.
	void cancel();

protected:
	bool eventFilter(QObject *watched, QEvent *event) override;

private:
	class Impl;
	std::unique_ptr<Impl> _impl;

};

} // namespace HqAi
