#pragma once

#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QString>

#include <optional>
#include <vector>

namespace HqAi {

struct Command {
	QString title;
	QString prompt;
	bool message = false;
};

[[nodiscard]] inline bool ValidCommands(const std::vector<Command> &commands) {
	if (commands.size() > 20) {
		return false;
	}
	for (const auto &command : commands) {
		if (command.title.trimmed().isEmpty() || command.title.size() > 30
			|| command.prompt.trimmed().isEmpty() || command.prompt.size() > 1000) {
			return false;
		}
	}
	return true;
}

[[nodiscard]] inline QJsonArray EncodeCommands(const std::vector<Command> &commands) {
	auto result = QJsonArray();
	for (const auto &command : commands) {
		result.append(QJsonObject{
			{ QString::fromLatin1("title"), command.title },
			{ QString::fromLatin1("prompt"), command.prompt },
			{ QString::fromLatin1("message"), command.message },
		});
	}
	return result;
}

[[nodiscard]] inline std::optional<std::vector<Command>> DecodeCommands(
		const QJsonArray &data) {
	if (data.size() > 20) {
		return std::nullopt;
	}
	auto result = std::vector<Command>();
	for (const auto &value : data) {
		const auto object = value.toObject();
		const auto title = object.value(QString::fromLatin1("title"));
		const auto prompt = object.value(QString::fromLatin1("prompt"));
		const auto message = object.value(QString::fromLatin1("message"));
		if (object.size() != 3 || !title.isString()
			|| !prompt.isString() || !message.isBool()) {
			return std::nullopt;
		}
		result.push_back({ title.toString(), prompt.toString(), message.toBool() });
	}
	return ValidCommands(result) ? std::make_optional(result) : std::nullopt;
}

[[nodiscard]] std::vector<Command> Commands();
[[nodiscard]] bool WriteCommands(const std::vector<Command> &commands);
[[nodiscard]] bool WriteLikeMe();
void SetWriteLikeMe(bool value);
[[nodiscard]] QString ReplyStyle();
void SetReplyStyle(const QString &value);

} // namespace HqAi
