#pragma once

#include "ayu/ai/hq_ai_provider.h"

#include <functional>

namespace HqAi {

[[nodiscard]] std::vector<Provider> ProviderPresets();
[[nodiscard]] std::vector<QString> LikelyEfforts(const Provider &provider, const QString &model);
[[nodiscard]] bool ValidBase(QUrl base);
[[nodiscard]] QString Recipient(Provider provider);
[[nodiscard]] QString Disclosure(Provider provider);
[[nodiscard]] QString Cost(Provider provider);
void DetectLocal(QObject *context, std::function<void(std::vector<Provider>)> done);
void ResolveBase(QObject *context, QUrl base, std::function<void(QUrl)> done);
[[nodiscard]] QUrl ProviderEndpoint(QUrl base, QString path);
void LocalContext(QObject *context, Provider provider, QString model,
	std::function<void(int)> done);

} // namespace HqAi
