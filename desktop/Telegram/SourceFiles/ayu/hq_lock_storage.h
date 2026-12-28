#pragma once

#include "ayu/hq_lock_policy.h"

#include <QtCore/QDataStream>
#include <QtCore/QIODevice>

namespace AyuLock {

inline void Decode(Policy &policy, const QByteArray &bytes, quint64 account) {
	if (bytes.isNull()) {
		return;
	}
	auto stream = QDataStream(bytes);
	auto owner = quint64();
	auto delay = quint8();
	auto count = quint32();
	stream >> owner >> delay >> count;
	if (stream.status() != QDataStream::Ok
		|| owner != account
		|| delay > quint8(Delay::Minimize)
		|| stream.device()->bytesAvailable() != qint64(count) * 8) {
		policy.failed = true;
		return;
	}
	policy.delay = Delay(delay);
	for (auto i = quint32(); i != count; ++i) {
		auto value = quint64();
		stream >> value;
		if (!value || !policy.locked.insert(value).second) {
			policy.failed = true;
			return;
		}
	}
}

[[nodiscard]] inline QByteArray Encode(const Policy &policy, quint64 account) {
	auto bytes = QByteArray();
	auto stream = QDataStream(&bytes, QIODevice::WriteOnly);
	stream << quint64(account) << quint8(policy.delay)
		<< quint32(policy.locked.size());
	for (const auto id : policy.locked) {
		stream << quint64(id);
	}
	return bytes;
}

} // namespace AyuLock
