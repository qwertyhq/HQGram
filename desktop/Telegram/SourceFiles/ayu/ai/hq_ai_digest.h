#pragma once

#include "ayu/ai/hq_ai_action.h"
#include "ayu/ai/hq_ai_tools.h"
#include "rpl/producer.h"
#include "base/basic_types.h"

namespace Window { class SessionController; }

namespace HqAi {

struct DigestIssue {
	QString text;
	QString error;
	int waiting = 0;
	ToolLabels labels;
	bool read = false;
};

QJsonArray DigestData(quint64 selfId);
bool SaveDigestData(quint64 selfId, QJsonArray digests);
QJsonArray DigestState(Main::Session *session);
QString PrepareDigest(Main::Session *session, const ToolLabels &labels, ActionCard &card);
void SubmitDigest(Main::Session *session, ActionCard card, ActionDone done);
enum class DigestFolderStatus { Loading, Ready, Missing };
DigestFolderStatus CheckDigestFolder(Main::Session *session,
	const QJsonObject &config, QString *renamed = nullptr);
bool DigestRunning(Main::Session *session, QString id);
void StopDigest(Main::Session *session, QString id);
rpl::producer<> DigestUpdates();
QString DigestProgress(Main::Session *session, QString id);
void DigestProgressUpdate(Main::Session *session, const QJsonObject &config, QString text);
void ShowDigestProgress(Main::Session *session, QString id);
void StartDigests(Main::Session *session);
void StartDigest(Main::Session *session, QString id);
void RunOnce(Main::Session *session, QJsonObject config);
bool DigestActive(Main::Session *session, const QJsonObject &config);
bool DigestStopping(Main::Session *session, const QJsonObject &config);
void RunMissed(
	not_null<Window::SessionController*> controller,
	std::vector<History*> chats);
void RunDigest(Main::Session *session, QJsonObject config,
	std::function<void(DigestIssue)> done);
void NotifyDigest(Main::Session *session, QString title, QString conversationId);
void ShowDigests(Window::SessionController *controller);
void ShowFolderDigest(Window::SessionController *controller, int folderId);

} // namespace HqAi
