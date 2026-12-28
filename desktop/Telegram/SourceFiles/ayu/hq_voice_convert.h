#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QString>
#include <QtCore/QVector>
#include <atomic>

namespace Ayu::Voice {

inline constexpr auto kFrequency = 48000;
inline constexpr auto kMaxDuration = qint64(60 * 60 * 1000);

enum class Error {
	None,
	Invalid,
	TooLong,
	Cancelled,
};

struct Result {
	QByteArray bytes;
	QVector<signed char> waveform;
	qint64 duration = 0;
	Error error = Error::Invalid;
};

[[nodiscard]] Result Convert(
	const QString &path,
	const QByteArray &content,
	const std::atomic<bool> &cancelled);

} // namespace Ayu::Voice
