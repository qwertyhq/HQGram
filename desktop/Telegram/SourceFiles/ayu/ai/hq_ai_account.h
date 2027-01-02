#pragma once

#include "rpl/producer.h"
#include <QtCore/QJsonObject>
#include <QtCore/QString>
#include <vector>
#include <functional>

namespace HqAi {

[[nodiscard]] QString ModelSlug();
void SetModel(QString slug);
[[nodiscard]] QString Effort();
void SetEffort(QString effort);
void WithToken(QObject *context, std::function<void(QByteArray, QString)> done);
[[nodiscard]] bool Enabled();
[[nodiscard]] bool SignedIn();
[[nodiscard]] bool SigningIn();
[[nodiscard]] bool Returning();
[[nodiscard]] QString Email();
[[nodiscard]] bool ButtonEnabled();
void SetButtonEnabled(bool enabled);
enum class Place { Field, Header, Side };
[[nodiscard]] bool Shown(Place place);
void SetShown(Place place, bool shown);
[[nodiscard]] QJsonArray DigestData(quint64 selfId);
bool SaveDigestData(quint64 selfId, QJsonArray digests);
[[nodiscard]] QJsonObject ChatData(quint64 selfId);
bool SaveChatData(quint64 selfId, QJsonObject data);
void SaveChatDataLater(quint64 selfId, QJsonObject data, std::function<void()> failed);
[[nodiscard]] bool ChatIntroduced(quint64 selfId);
void AcceptChat(quint64 selfId);
[[nodiscard]] std::vector<quint64> Permissions(quint64 selfId);
bool Revoke(quint64 selfId, quint64 peerId);
bool RevokeAll(quint64 selfId);
void ResetPermissions();
[[nodiscard]] rpl::producer<quint64> PermissionResets();
[[nodiscard]] bool Permitted(quint64 selfId, quint64 peerId);
void Permit(quint64 selfId, quint64 peerId);
void SignOut(std::function<void(QString)> done);
void ClearAccount();
void SignIn(std::function<void(QString, bool)> done, bool different = false);
void CancelSignIn();
[[nodiscard]] rpl::producer<> Changes();
[[nodiscard]] rpl::producer<> ProviderChanges();

} // namespace HqAi
