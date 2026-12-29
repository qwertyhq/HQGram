#pragma once

#include "base/basic_types.h"

#include <QtCore/QString>

namespace HqAi {

void ActivateDigestNotification(QString token);
QString DigestNotificationBody(const QString &token);
bool PostDigestNotification(
	const QString &token,
	const QString &text,
	Fn<void()> failed);
void ClearDigestNotification(const QString &token);

} // namespace HqAi
