#pragma once

#include "ayu/hq_rotation_data.h"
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

enum class Status {
	Stopped,
	Active,
	Restoring,
	Manual,
	Updating,
	Refused,
};

struct SectionStatus {
	Status status = Status::Stopped;
	int index = -1;
	int nextIndex = -1;
	qint64 next = 0;
	qint64 blockedUntil = 0;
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
[[nodiscard]] SectionStatus CurrentSection(
	not_null<Main::Session*> session,
	bool emoji);
[[nodiscard]] rpl::producer<> Changes(not_null<Main::Session*> session);
void Configure(
	not_null<Main::Session*> session,
	Config config,
	bool replaceCollectible,
	Fn<void(ConfigureResult)> done);
void Disable(not_null<Main::Session*> session);
void Show(not_null<Window::SessionController*> controller);

} // namespace AyuRotation
