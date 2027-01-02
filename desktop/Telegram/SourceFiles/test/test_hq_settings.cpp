#include "base/basic_types.h"
#include "rpl/rpl.h"
#include "ayu/ayu_settings.h"
#include "ayu/ayu_ui_settings.h"

#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QSaveFile>
#include <QtCore/QTemporaryDir>
#include <QtCore/QUuid>

#include <cassert>
#include <cstdlib>
#include <optional>

using json = nlohmann::json;

namespace base::assertion {
void log(const char *, const char *, int) { std::abort(); }
} // namespace base::assertion

namespace {

QString Path;
bool LaunchGhost = false;

QString SettingsPath() {
	return Path;
}

bool cGhost() {
	return LaunchGhost;
}

void Write(const QByteArray &bytes) {
	auto file = QFile(Path);
	assert(file.open(QIODevice::WriteOnly));
	assert(file.write(bytes) == bytes.size());
}

QByteArray Read(const QString &path) {
	auto file = QFile(path);
	assert(file.open(QIODevice::ReadOnly));
	return file.readAll();
}

} // namespace

namespace AyuAssets {
QString knownIcon(const QString &name) {
	return name;
}
} // namespace AyuAssets

namespace Platform {
bool IsTranslateProviderAvailable() {
	return true;
}
} // namespace Platform

AyuSettings::AyuSettings() = default;

#define LOG(message)
#include "settings.inc"
#undef LOG

int main(int argc, char **argv) {
	assert(argc == 2);
	const auto scenario = QByteArray(argv[1]);
	auto folder = QTemporaryDir();
	assert(folder.isValid());
	Path = folder.filePath(u"ayu_settings.json"_q);
	const auto damaged = (scenario == "partial")
		? QByteArray(R"({"filtersEnabled":true,"sendReadMessages":false,"disableAds":[]})")
		: QByteArray("{\"filtersEnabled\":");
	if (scenario == "damaged" || scenario == "partial") {
		Write(damaged);
	} else if (scenario == "unreadable") {
		assert(QDir().mkdir(Path));
	} else if (scenario == "legacy") {
		Write(R"({"sendReadMessages":false,"filtersEnabled":true})");
	} else if (scenario == "newer" || scenario == "ghost") {
		Write(R"({
			"filtersEnabled": true,
			"useGlobalGhostMode": false,
			"ghostModeSettings": {"42":{"sendReadMessages":false,"future":3}},
			"messageShotSettings": {"future":true},
			"future": {"items":[7,8]}
		})");
	}
	LaunchGhost = (scenario == "ghost" || scenario == "global");
	AyuSettings::save();
	AyuSettings::load();
	if (scenario == "unreadable") {
		assert(QDir().rmdir(Path));
		AyuSettings::save();
		assert(!QFile::exists(Path));
		return 0;
	}
	const auto &settings = AyuSettings::getInstance();
	auto &first = AyuSettings::ghost(uint64(42));
	if (LaunchGhost) {
		assert(first.isGhostModeActive());
		assert(!first.sendOnlinePackets() && !first.sendReadMessages());
		assert(!first.sendReadStories() && !first.sendUploadProgress());
		assert(first.sendOfflinePacketAfterOnline());
		first.setSendReadMessages(true);
		assert(AyuSettings::ghost(uint64(42)).sendReadMessages());
		const auto &second = AyuSettings::ghost(uint64(43));
		assert(second.isGhostModeActive() == (scenario == "ghost"));
		assert((&first == &second) == (scenario == "global"));
	} else if (scenario == "newer" || scenario == "legacy" || scenario == "partial") {
		assert(settings.filtersEnabled());
		assert(!first.sendReadMessages() && first.sendOnlinePackets());
	} else {
		assert(first.sendReadMessages() && !settings.filtersEnabled());
	}
	AyuSettings::save();
	const auto saved = json::parse(Read(Path).toStdString());
	if (scenario == "damaged" || scenario == "partial") {
		const auto files = QDir(folder.path()).entryList(
			{ u"ayu_settings.json.broken-*"_q }, QDir::Files);
		assert(files.size() == 1);
		assert(Read(folder.filePath(files.front())) == damaged);
	} else if (scenario == "newer") {
		assert(saved.at("future").at("items").at(1) == 8);
		assert(saved.at("messageShotSettings").at("future") == true);
		assert(saved.at("ghostModeSettings").at("42").at("future") == 3);
		assert(saved.at("filtersEnabled") == true);
	} else if (scenario == "legacy") {
		assert(saved.at("ghostModeSettings").at("0").at("sendReadMessages") == false);
	}
}
