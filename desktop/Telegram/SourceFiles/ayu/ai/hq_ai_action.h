#pragma once

#include "ayu/ai/hq_ai_file_types.h"

#include <QtCore/QDateTime>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonDocument>
#include <QtCore/QJsonObject>
#include <QtCore/QSet>
#include <QtCore/QStringList>
#include <QtCore/QUuid>

#include <functional>
#include <vector>

class History;
namespace Window { class SessionController; }
namespace Main { class Session; }

namespace HqAi {

struct ToolLabels;

enum class ActionState {
	Waiting, Running, Done, Failed, Declined, Skipped, Expired, Unknown,
};

struct ActionCard {
	QString id = QUuid::createUuid().toString();
	QString callId;
	int entry = 0;
	ActionState state = ActionState::Waiting;
	QString name;
	QString title;
	QString detail;
	QString text;
	QStringList lines;
	QString result;
	QString reason;
	QDateTime at;
	QJsonObject args;
	QJsonObject snapshot;
	QJsonObject undo;
	std::vector<History*> chats;
	std::vector<History*> sources;
	std::vector<History*> selected;
	std::vector<FileAttachment> files;
	bool edited = false;

	bool unchanged(const ActionCard &current) const {
		return chats == current.chats && snapshot == current.snapshot;
	}

	bool pending() const {
		return state == ActionState::Waiting || state == ActionState::Running;
	}

	template <typename Save>
	bool begin(Save save) {
		if (state != ActionState::Waiting) {
			return false;
		}
		state = ActionState::Running;
		if (!save()) {
			state = ActionState::Failed;
			reason = "storage failed";
			return false;
		}
		return true;
	}

	void expire() {
		if (pending()) {
			state = (state == ActionState::Running)
				? ActionState::Unknown : ActionState::Expired;
		}
	}

	QJsonObject record() const {
		return { {"entry", entry}, {"name", name}, {"state", int(state)},
			{"title", title}, {"result", result} };
	}

	static ActionCard restore(const QJsonObject &data) {
		auto card = ActionCard();
		card.entry = data["entry"].toInt();
		card.name = data["name"].toString();
		card.title = data["title"].toString();
		card.result = data["result"].toString();
		card.state = ActionState(data["state"].toInt());
		card.expire();
		return card;
	}

	QString output() const {
		auto value = QJsonObject{{"status", state == ActionState::Done ? "done"
			: state == ActionState::Declined ? "declined"
			: state == ActionState::Skipped ? "skipped" : "failed"}};
		if (!reason.isEmpty()) {
			value.insert("reason", reason);
		}
		if (edited) {
			value.insert("edited", true);
		}
		return QString::fromUtf8(QJsonDocument(value).toJson(QJsonDocument::Compact));
	}
};

struct ActionLimit {
	int count = 0;
	QSet<History*> recipients;

	bool accept(const std::vector<History*> &chats) {
		auto next = recipients;
		for (const auto chat : chats) {
			next.insert(chat);
		}
		if (count >= 10 || next.size() > 10) {
			return false;
		}
		++count;
		recipients = std::move(next);
		return true;
	}
};

struct ActionResult {
	bool success = false;
	QString result;
	QString reason;
	QJsonObject undo;
};

using ActionDone = std::function<void(ActionResult)>;

QString PrepareSetting(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitSetting(Main::Session *session, ActionCard card, ActionDone done);
QJsonObject AssistantSettings(Main::Session *session);
QString PrepareScreen(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitScreen(Main::Session *session, ActionCard card, ActionDone done);
void OpenScreen(Window::SessionController *controller, QString screen);
void SubmitAction(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareSend(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitSend(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareOrganize(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitOrganize(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareMessages(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitMessages(Main::Session *session, ActionCard card, ActionDone done);

QString PrepareRemove(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitRemove(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareFolder(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitFolder(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareCreate(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitCreate(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareScheduled(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitScheduled(Main::Session *session, ActionCard card, ActionDone done);
QString PrepareLocal(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitLocal(Main::Session *session, ActionCard card, ActionDone done);

} // namespace HqAi
