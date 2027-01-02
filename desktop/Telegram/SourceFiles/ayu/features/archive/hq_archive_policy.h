#pragma once

#include "ayu/features/archive/hq_archive_rules.h"
#include "ayu/data/entities.h"

namespace Main {
class Session;
} // namespace Main

namespace Ayu::Archive {

struct Attachment {
	QString source;
	QString name;
	Fn<QByteArray()> read;
};

struct Usage {
	int64 metadata = 0;
	int64 attachments = 0;
};

[[nodiscard]] Category PeerCategory(not_null<PeerData*> peer);
[[nodiscard]] bool CategoryEnabled(not_null<Main::Session*> session, Category category);
void SetCategoryEnabled(not_null<Main::Session*> session, Category category, bool enabled);
[[nodiscard]] Rule ChatRule(not_null<PeerData*> peer);
void SetChatRule(not_null<PeerData*> peer, Rule rule);
[[nodiscard]] bool ShouldSave(not_null<PeerData*> peer, bool enabled = true);
[[nodiscard]] int LimitMiB(not_null<Main::Session*> session);
void SetLimitMiB(not_null<Main::Session*> session, int limitMiB);
void QueueTask(Fn<void()> task);
void CleanupAttachments(ID userId);
[[nodiscard]] rpl::producer<> Cleared(not_null<Main::Session*> session);
void ClearAccount(not_null<Main::Session*> session, Fn<void()> done);
void RequestUsage(not_null<Main::Session*> session, Fn<void(Usage)> done);
void PreserveAttachments(
	ID userId,
	int limitMiB,
	std::vector<Attachment> attachments,
	Fn<bool(std::vector<std::string>)> saved);

} // namespace Ayu::Archive
