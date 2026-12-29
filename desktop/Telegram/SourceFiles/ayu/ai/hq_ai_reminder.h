#pragma once

#include <QtCore/QDateTime>
#include <QtCore/QRegularExpression>
#include <QtCore/QString>

#include <functional>
#include <utility>
#include <vector>

#include <gsl/gsl>

class History;
namespace Api { struct MessageToSend; }
namespace Ui { class VerticalLayout; }
namespace Window { class SessionController; }

namespace HqAi {

struct ReminderItem {
	QString text;
	QDateTime time;
};

struct ReminderClaim {
	[[nodiscard]] bool take() {
		return !std::exchange(sent, true);
	}

	bool sent = false;
};

[[nodiscard]] inline QString TaskText(QString answer) {
	static const auto mark = QRegularExpression(
		QStringLiteral("[ \\t]*\\{\\{[^\\n]*?(?:\\}\\}|(?=\\n)|$)"));
	answer.remove(mark);
	return answer.trimmed();
}

[[nodiscard]] inline std::vector<ReminderItem> ReminderItems(
		const QString &answer,
		const QDateTime &now) {
	static const auto bullet = QRegularExpression(QStringLiteral("^\\s*[-*•]\\s+"));
	static const auto marker = QRegularExpression(
		QStringLiteral("\\{\\{([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2})\\}\\}$"));
	static const auto references = QRegularExpression(
		QStringLiteral("\\s*\\[[0-9]+(?:\\s*[,;]\\s*[0-9]+)*\\]"));
	auto result = std::vector<ReminderItem>();
	for (auto line : answer.split('\n')) {
		if (!line.contains(bullet)) {
			continue;
		}
		line = line.trimmed();
		auto time = now.addDays(1);
		time.setTime(QTime(9, 0));
		const auto match = marker.match(line);
		if (match.hasMatch() && line.count(QStringLiteral("{{")) == 1) {
			const auto candidate = QDateTime::fromString(
				match.captured(1), QStringLiteral("yyyy-MM-dd'T'HH:mm"));
			if (candidate.isValid() && candidate > now) {
				time = candidate;
			}
		}
		line = TaskText(line);
		line.remove(bullet);
		line.remove(references);
		line.remove(QStringLiteral("**"));
		line = line.trimmed();
		if (!line.isEmpty()) {
			result.push_back({ std::move(line), time });
		}
	}
	return result;
}

[[nodiscard]] Api::MessageToSend AssistantMessage(
	gsl::not_null<History*> history,
	QString text,
	int scheduled);
[[nodiscard]] QString ReminderInstructions();
void AddReminder(
	gsl::not_null<Ui::VerticalLayout*> content,
	gsl::not_null<Window::SessionController*> controller,
	gsl::not_null<History*> history,
	const QString &answer,
	std::function<bool()> allowed);

} // namespace HqAi
