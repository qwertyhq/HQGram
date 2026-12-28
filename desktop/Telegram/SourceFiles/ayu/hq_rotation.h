#pragma once

#include "rpl/producer.h"

#include <QtCore/QStringList>

#include <vector>

namespace Main {
class Session;
} // namespace Main

namespace Window {
class SessionController;
} // namespace Window

namespace AyuRotation {

struct Config {
	QStringList bios;
	std::vector<uint64> emoji;
	int interval = 10800;
	bool random = false;
	bool enabled = false;
};

enum class Status {
	Stopped,
	Active,
	Restoring,
	Manual,
	Failed,
};

enum class ConfigureResult {
	Applied,
	CollectibleConfirmation,
	Invalid,
	Failed,
};

void Start(not_null<Main::Session*> session);
void ManualBio(not_null<Main::Session*> session);
void ManualEmoji(not_null<Main::Session*> session);
[[nodiscard]] Config GetConfig(not_null<Main::Session*> session);
[[nodiscard]] Status CurrentStatus(not_null<Main::Session*> session);
[[nodiscard]] rpl::producer<> Changes(not_null<Main::Session*> session);
void Configure(
	not_null<Main::Session*> session,
	Config config,
	bool replaceCollectible,
	Fn<void(ConfigureResult)> done);
void Disable(not_null<Main::Session*> session);
void Show(not_null<Window::SessionController*> controller);

} // namespace AyuRotation
