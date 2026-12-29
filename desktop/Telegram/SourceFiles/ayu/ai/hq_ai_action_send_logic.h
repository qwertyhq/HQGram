#pragma once

#include "ayu/ai/hq_ai_file_types.h"

#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QSet>
#include <QtCore/QJsonObject>
#include <QtCore/QRegularExpression>
#include <cmath>
#include <limits>

namespace HqAi {

struct SendActionArguments {
	QString error;
	QString chat;
	QString text;
	QDateTime at;
	int reply = 0;
	std::vector<int> attachments;
};

inline SendActionArguments ParseSendAction(
		const QString &name,
		const QJsonObject &args,
		const QDateTime &now) {
	auto result = SendActionArguments();
	const auto reminder = name == "remind";
	const auto fail = [&] {
		result.error = "invalid arguments";
		return result;
	};
	if ((!reminder && name != "send_message")
		|| args.size() != (reminder ? 2 : 5)
		|| !args["text"].isString() || !args.contains("at")
		|| (!reminder && (!args["chat"].isString() || !args.contains("reply_to")
			|| !args["attachments"].isArray()))) {
		return fail();
	}
	if (!reminder) {
		const auto numbers = args["attachments"].toArray();
		auto seen = QSet<int>();
		if (numbers.size() > kAttachmentLimit) {
			return fail();
		}
		for (const auto &number : numbers) {
			const auto value = number.toDouble(-1);
			if (!number.isDouble() || value < 1 || value > kAttachmentLimit
				|| std::floor(value) != value || seen.contains(int(value))) {
				return fail();
			}
			seen.insert(int(value));
			result.attachments.push_back(int(value));
		}
	}
	result.text = args["text"].toString();
	if ((result.text.trimmed().isEmpty() && result.attachments.empty())
		|| result.text.size() > 4096) {
		return fail();
	}
	result.chat = reminder ? QString("me") : args["chat"].toString();
	static const auto label = QRegularExpression("^(?:me|c[1-9][0-9]*)$");
	if (!label.match(result.chat).hasMatch()) {
		return fail();
	}
	const auto reply = args["reply_to"];
	if (!reminder && !reply.isNull()) {
		const auto value = reply.toDouble(-1);
		if (!reply.isDouble() || value < 1 || value > 2147483647
			|| std::floor(value) != value) {
			return fail();
		}
		result.reply = int(value);
	}
	if (!args["at"].isNull() || reminder) {
		if (!args["at"].isString()) {
			return fail();
		}
		const auto text = args["at"].toString();
		result.at = QDateTime::fromString(text, "yyyy-MM-dd'T'HH:mm");
		if (!result.at.isValid()
			|| result.at.toSecsSinceEpoch() > std::numeric_limits<qint32>::max()
			|| result.at.toString("yyyy-MM-dd'T'HH:mm") != text) {
			return fail();
		}
		if (result.at <= now) {
			if (!reminder) {
				result.error = "scheduled time is in the past";
				return result;
			}
			result.at = QDateTime(now.date().addDays(1), QTime(9, 0));
		}
	}
	return result;
}

inline QString SelectSendFiles(
		const std::vector<int> &numbers,
		std::vector<FileAttachment> &files) {
	auto selected = std::vector<FileAttachment>();
	auto seen = QSet<QString>();
	auto total = qint64(0);
	for (const auto number : numbers) {
		if (number < 1 || number > int(files.size()) || number > kAttachmentLimit) {
			return "unknown attachment";
		}
		const auto &file = files[number - 1];
		if (file.id.isEmpty() || file.data.isEmpty() || file.size != file.data.size()
			|| file.data.size() > kFileByteLimit || seen.contains(file.id)) {
			return "attachment unavailable";
		}
		total += file.data.size();
		if (total > kAttachmentByteLimit) {
			return "attachments too large";
		}
		seen.insert(file.id);
		selected.push_back(file);
	}
	files = std::move(selected);
	return {};
}

} // namespace HqAi
