#pragma once

#include "base/basic_types.h"

#include <QtCore/QString>

namespace Main { class Session; }

namespace HqAi {

struct ToolLabels;

enum class DialogNotice { Answer, Decision, Failure };

#ifndef Q_OS_MACOS
bool ActivateAssistantNotification(quint64 sessionId, qint64 messageId);
#endif // !Q_OS_MACOS

void NotifyDialog(Main::Session *session, const QString &conversation,
	DialogNotice kind, QString text, const ToolLabels &labels);
void ClearDialogNotification(Main::Session *session, const QString &conversation);
void ActivateDigestNotification(QString token);
QString DigestNotificationBody(const QString &token);
QString DigestNotificationTitle(const QString &token);
bool PostDigestNotification(
	const QString &token,
	const QString &text,
	Fn<void()> failed);
void ClearDigestNotification(const QString &token);

} // namespace HqAi
