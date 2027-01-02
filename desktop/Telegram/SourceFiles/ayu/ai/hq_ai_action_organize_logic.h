#pragma once

#include <QtCore/QJsonObject>
#include <QtCore/QJsonArray>
#include <QtCore/QSet>
#include <QtCore/QStringList>

#include <algorithm>

namespace HqAi {

inline constexpr auto kOrganizeCardLimit = 200;

inline bool OrganizeCardSizeValid(qsizetype count) {
	return count > 0 && count <= kOrganizeCardLimit;
}

inline qsizetype OrganizeChatExcess(qsizetype count, qsizetype limit) {
	return std::max(qsizetype(0), count - limit);
}

inline bool OrganizeUndoMatches(const QJsonObject &expected, const QJsonObject &current) {
	return expected == current;
}

inline bool OrganizeUndoCanApply(
		const QJsonObject &expected,
		const QJsonObject &current,
		const QStringList &selected) {
	for (const auto &key : selected) {
		if (!expected.contains(key) || !current.contains(key)
			|| !OrganizeUndoMatches(expected[key].toObject(), current[key].toObject())) {
			return false;
		}
	}
	return !selected.empty();
}

inline QJsonArray OrganizeRemainingPins(const QJsonArray &order, const QStringList &moved) {
	auto result = QJsonArray();
	for (const auto &id : order) {
		if (!moved.contains(id.toString())) result.append(id);
	}
	return result;
}

inline bool OrganizePinOrdersMatch(const QJsonObject &expected, const QJsonObject &current) {
	for (auto i = current.begin(); i != current.end(); ++i) {
		if (!expected.contains(i.key()) || expected[i.key()] != i.value()) return false;
	}
	return !current.empty();
}

inline qsizetype OrganizePinExcess(const QJsonArray &pinned, const QJsonArray &selected, int limit) {
	auto ids = QSet<QString>();
	for (const auto &id : pinned) ids.insert(id.toString());
	for (const auto &id : selected) ids.insert(id.toString());
	return OrganizeChatExcess(ids.size(), limit);
}

inline bool OrganizeCanPin(const QJsonArray &pinned, const QJsonArray &selected, int limit) {
	return OrganizePinExcess(pinned, selected, limit) == 0;
}

} // namespace HqAi
