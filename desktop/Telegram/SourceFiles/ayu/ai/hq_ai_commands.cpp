#include "ayu/ai/hq_ai_commands.h"

#include "ayu/ai/hq_ai_text.h"
#include "core/application.h"
#include "core/core_settings.h"

#include <QtCore/QJsonDocument>

namespace HqAi {
namespace {

constexpr auto kCommands = "hq-ai/commands";
constexpr auto kWriteLikeMe = "hq-ai/write-like-me";
constexpr auto kReplyStyle = "hq-ai/reply-style";

} // namespace

std::vector<Command> Commands() {
	const auto bytes = Core::App().settings().readPref<QByteArray>(kCommands);
	if (bytes.isEmpty()) {
		return {
			{ Text("Translate to Russian", "Перевести на русский"),
				Text("Translate the selected message into Russian. Return only the translation.",
					"Переведи выбранное сообщение на русский язык. Верни только перевод."), true },
			{ Text("Key points", "Выделить главное"),
				Text("List the key points briefly with [N] references.",
					"Кратко перечисли главные мысли со ссылками [N]."), false },
		};
	}
	const auto document = QJsonDocument::fromJson(bytes);
	const auto commands = document.isArray()
		? DecodeCommands(document.array())
		: std::nullopt;
	return commands.value_or(std::vector<Command>());
}

bool WriteCommands(const std::vector<Command> &commands) {
	if (!ValidCommands(commands)) {
		return false;
	}
	Core::App().settings().writePref<QByteArray>(kCommands,
		QJsonDocument(EncodeCommands(commands)).toJson(QJsonDocument::Compact));
	Core::App().saveSettings();
	return true;
}

bool WriteLikeMe() {
	return Core::App().settings().readPref<bool>(kWriteLikeMe);
}

void SetWriteLikeMe(bool value) {
	Core::App().settings().writePref<bool>(kWriteLikeMe, value);
	Core::App().saveSettings();
}

QString ReplyStyle() {
	return QString::fromUtf8(Core::App().settings().readPref<QByteArray>(kReplyStyle))
		.left(500);
}

void SetReplyStyle(const QString &value) {
	Core::App().settings().writePref<QByteArray>(kReplyStyle, value.left(500).toUtf8());
	Core::App().saveSettings();
}

} // namespace HqAi
