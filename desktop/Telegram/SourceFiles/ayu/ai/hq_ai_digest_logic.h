#pragma once

#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QTimeZone>
#include <QtCore/QMap>
#include <QtCore/QRegularExpression>
#include <vector>

namespace HqAi {

inline std::vector<int> CompactDigestReferences(QString &text, int available) {
	static const auto pattern = QRegularExpression(R"(\[([0-9]+)\])");
	auto matches = pattern.globalMatch(text);
	auto used = QMap<int, int>();
	auto indices = std::vector<int>();
	auto result = QString();
	auto offset = qsizetype(0);
	while (matches.hasNext()) {
		const auto match = matches.next();
		const auto number = match.captured(1).toInt();
		result += text.mid(offset, match.capturedStart() - offset);
		offset = match.capturedEnd();
		if (number > 0 && number <= available) {
			if (!used.contains(number)) {
				indices.push_back(number - 1);
				used.insert(number, int(indices.size()));
			}
			result += '[' + QString::number(used.value(number)) + ']';
		}
	}
	text = result + text.mid(offset);
	return indices;
}

inline QString DigestDue(const QJsonObject &config, QDateTime now) {
	const auto time = QTime::fromString(config["time"].toString(), "HH:mm");
	if (!config["enabled"].toBool() || !time.isValid()) {
		return {};
	}
	const auto days = config["days"].toArray();
	const auto names = QStringList{"mon", "tue", "wed", "thu", "fri", "sat", "sun"};
	for (auto offset : {0, -1}) {
		const auto date = now.date().addDays(offset);
		const auto key = date.toString(Qt::ISODate);
		const auto scheduled = QDateTime(date, time, now.timeZone());
		if (key > config["started"].toString()
			&& (days.isEmpty() || days.contains(names[date.dayOfWeek() - 1]))
			&& scheduled >= now.addSecs(-12 * 3600) && scheduled <= now
			&& scheduled.toSecsSinceEpoch() >= config["created"].toInteger()) {
			return key;
		}
	}
	return {};
}

} // namespace HqAi
