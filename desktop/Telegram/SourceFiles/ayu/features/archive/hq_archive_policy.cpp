#include "ayu/features/archive/hq_archive_policy.h"

#include "ayu/features/archive/hq_archive_budget.h"
#include "ayu/data/ayu_database.h"
#include "data/data_channel.h"
#include "data/data_chat.h"
#include "data/data_user.h"
#include "main/main_session.h"
#include "storage/storage_account.h"

#include <QtCore/QDir>
#include <QtCore/QFileInfo>
#include <crl/crl_queue.h>

namespace Ayu::Archive {
namespace {

constexpr auto kLimitKey = "hq.archive.limitMiB";

crl::queue &Queue() {
	static auto queue = crl::queue();
	return queue;
}

std::string CategoryKey(Category category) {
	return "hq.archive.category." + std::to_string(int(category));
}

std::string ChatKey(not_null<PeerData*> peer) {
	return "hq.archive.chat." + std::to_string(peer->id.value);
}

QString AttachmentRoot(ID userId) {
	return QDir(u"./tdata/hq-archive"_q).absoluteFilePath(
		QString::number(userId));
}

int64 MetadataSize() {
	auto result = int64(0);
	for (const auto &suffix : { u""_q, u"-wal"_q, u"-shm"_q }) {
		result += QFileInfo(u"./tdata/ayudata.db"_q + suffix).size();
	}
	return result;
}

} // namespace

Category PeerCategory(not_null<PeerData*> peer) {
	if (const auto user = peer->asUser()) {
		return user->isBot() ? Category::Bots : Category::Personal;
	} else if (const auto channel = peer->asChannel()) {
		return channel->isMegagroup() ? Category::Groups : Category::Channels;
	}
	return Category::Groups;
}

bool CategoryEnabled(not_null<Main::Session*> session, Category category) {
	return session->local().readPref<bool>(CategoryKey(category), true);
}

void SetCategoryEnabled(
		not_null<Main::Session*> session,
		Category category,
		bool enabled) {
	session->local().writePref<bool>(CategoryKey(category), enabled);
}

Rule ChatRule(not_null<PeerData*> peer) {
	auto &local = peer->session().local();
	auto value = local.readPref<int>(ChatKey(peer), int(Rule::Default));
	if (value == int(Rule::Default)) {
		if (const auto from = peer->migrateFrom()) {
			value = local.readPref<int>(ChatKey(from), int(Rule::Default));
			if (value != int(Rule::Default)) {
				local.writePref<int>(ChatKey(peer), value);
				local.clearPref(ChatKey(from));
			}
		}
	}
	return (value == int(Rule::Enabled))
		? Rule::Enabled
		: (value == int(Rule::Disabled)) ? Rule::Disabled : Rule::Default;
}

void SetChatRule(not_null<PeerData*> peer, Rule rule) {
	peer = peer->migrateToOrMe();
	auto &local = peer->session().local();
	if (rule == Rule::Default) {
		local.clearPref(ChatKey(peer));
	} else {
		local.writePref<int>(ChatKey(peer), int(rule));
	}
	if (const auto from = peer->migrateFrom()) {
		local.clearPref(ChatKey(from));
	}
}

bool ShouldSave(not_null<PeerData*> peer, bool enabled) {
	if (peer->isSecretChat()) {
		return false;
	}
	return SavesCategory(
		enabled && CategoryEnabled(&peer->session(), PeerCategory(peer)),
		ChatRule(peer));
}

int LimitMiB(not_null<Main::Session*> session) {
	const auto result = session->local().readPref<int>(kLimitKey, 0);
	return ValidLimit(result) ? result : 0;
}

void SetLimitMiB(not_null<Main::Session*> session, int limitMiB) {
	if (!ValidLimit(limitMiB)) {
		return;
	}
	session->local().writePref<int>(kLimitKey, limitMiB);
	const auto root = AttachmentRoot(ID(session->userId().bare));
	Queue().async([=] { Budget::Enforce(root, int64(limitMiB) * 1024 * 1024); });
}

void QueueTask(Fn<void()> task) {
	Queue().async(std::move(task));
}

void CleanupAttachments(ID userId) {
	const auto root = AttachmentRoot(userId);
	QueueTask([=] {
		if (const auto paths = AyuDatabase::getAttachmentPaths(userId)) {
			Budget::Prune(root, *paths);
		}
	});
}

void ClearAccount(not_null<Main::Session*> session, Fn<void()> done) {
	const auto userId = ID(session->userId().bare);
	QueueTask([=] {
		AyuDatabase::clearAccountArchive(userId);
		crl::on_main([=] { done(); });
	});
}

void RequestUsage(not_null<Main::Session*> session, Fn<void(Usage)> done) {
	const auto userId = ID(session->userId().bare);
	const auto root = AttachmentRoot(userId);
	const auto limit = LimitMiB(session);
	Queue().async([=] {
		if (const auto paths = AyuDatabase::getAttachmentPaths(userId)) {
			Budget::Prune(root, *paths);
		}
		Budget::Enforce(root, int64(limit) * 1024 * 1024);
		const auto usage = Usage{
			.metadata = MetadataSize(),
			.attachments = Budget::Size(root),
		};
		crl::on_main([=] { done(usage); });
	});
}

void PreserveAttachment(
		ID userId,
		int limitMiB,
		const QString &source,
		const QString &name,
		QByteArray bytes,
		Fn<void(QString)> saved) {
	const auto root = AttachmentRoot(userId);
	QueueTask([=] {
		const auto target = name.isEmpty() ? QString() : Budget::Path(root, name);
		const auto copied = !target.isEmpty()
			&& QDir().mkpath(root)
			&& Budget::Copy(source, target, bytes);
		saved(copied ? target : QString());
		Budget::Enforce(root, int64(limitMiB) * 1024 * 1024);
	});
}

} // namespace Ayu::Archive
