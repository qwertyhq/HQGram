#pragma once

#include <QtCore/QUrl>
#include <QtCore/QStringList>
#include <algorithm>
#include <vector>

namespace HqAi {

struct Provider {
	QString id;
	QString name;
	QUrl base;
	QString maskedKey;
	QStringList recent;
	bool local = false;
	bool allowDataCollection = false;
	bool tools = true;
	bool images = false;
	bool files = false;
	int context = 0;

	[[nodiscard]] bool subscription() const { return id.isEmpty(); }
};

[[nodiscard]] inline int RequestCharacters(
		int context, bool local, const QString &effort, int overhead) {
	const auto window = context > 0 ? context : local ? 8000 : 128000;
	const auto low = effort == "none" || effort == "minimal" || effort == "low";
	const auto high = effort == "high";
	const auto extended = effort == "xhigh" || effort == "max";
	const auto reserve = low ? 15 : high ? 40 : effort == "max" ? 60 : extended ? 50 : 25;
	const auto cap = low ? 160000 : high ? 320000 : extended ? 400000 : 240000;
	return int(std::clamp<qint64>(qint64(window) * (100 - reserve) / 50 - overhead, 2000, cap));
}

[[nodiscard]] Provider ActiveProvider();
[[nodiscard]] std::vector<Provider> Providers();
[[nodiscard]] bool ConnectProvider(Provider provider, QByteArray key);
[[nodiscard]] bool SelectProvider(QString id);
[[nodiscard]] bool RemoveProvider(QString id, bool eraseConversations);
void SetCapabilities(bool tools, bool images, bool files, int context);
void SetDataCollection(bool enabled);

} // namespace HqAi
