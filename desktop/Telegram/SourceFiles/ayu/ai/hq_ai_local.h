#pragma once

#include <functional>
#include <QtCore/QJsonObject>
#include <QtCore/QUrl>
#include <QtNetwork/QNetworkAccessManager>

namespace HqAi::Local {

[[nodiscard]] QJsonObject Read();
[[nodiscard]] bool Save(const QJsonObject &record);
void SaveLater(QJsonObject record, std::function<void(bool)> done);
[[nodiscard]] QString Host();
[[nodiscard]] QString Client();
[[nodiscard]] bool Matches(const QString &subject);
[[nodiscard]] bool Registered(const QJsonObject &record, bool enabled);
void Changed();
void Configure(QNetworkAccessManager &manager);
[[nodiscard]] QUrl AuthUrl(const QString &path);
[[nodiscard]] bool Open(const QUrl &url);
[[nodiscard]] QString Translate(const char *en, const char *ru);

} // namespace HqAi::Local
