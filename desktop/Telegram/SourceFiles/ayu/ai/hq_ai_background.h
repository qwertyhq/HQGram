#pragma once

#include <QtCore/QCoreApplication>
#include <QtCore/QPointer>
#include <QtCore/QThread>

#include <memory>

namespace HqAi {

#ifdef Q_OS_MACOS
[[nodiscard]] std::shared_ptr<void> AssistantActivity();
#else
[[nodiscard]] inline std::shared_ptr<void> AssistantActivity() {
	return {};
}
#endif // Q_OS_MACOS

class Background final : public QObject {
public:
	Background() : QObject(QCoreApplication::instance()) {
		_thread.setObjectName(QString::fromLatin1("Assistant"));
		_worker.moveToThread(&_thread);
		_thread.start();
	}

	~Background() {
		const auto main = thread();
		QMetaObject::invokeMethod(&_worker, [this, main] {
			_worker.moveToThread(main);
		}, Qt::BlockingQueuedConnection);
		_thread.quit();
		_thread.wait();
	}

	static QObject *worker() {
		static const auto instance = new Background();
		return &instance->_worker;
	}

private:
	QThread _thread;
	QObject _worker;

};

template <typename Work, typename Done>
void InBackground(QObject *context, Work work, Done done) {
	const auto guard = QPointer<QObject>(context);
	const auto main = QCoreApplication::instance();
	QMetaObject::invokeMethod(Background::worker(), [
		guard, main, work = std::move(work), done = std::move(done)
	]() mutable {
		QMetaObject::invokeMethod(main, [
			guard, result = work(), done = std::move(done)
		]() mutable {
			if (guard) {
				done(std::move(result));
			}
		}, Qt::QueuedConnection);
	}, Qt::QueuedConnection);
}

} // namespace HqAi
