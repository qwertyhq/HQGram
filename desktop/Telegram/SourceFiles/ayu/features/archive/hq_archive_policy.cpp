#include "ayu/features/archive/hq_archive_policy.h"

#include "ayu/features/archive/hq_archive_budget.h"
#include "ayu/data/ayu_database.h"
#include "ayu/hq_search_lang.h"
#include "base/weak_ptr.h"
#include "data/data_channel.h"
#include "data/data_chat.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "storage/storage_account.h"
#include "ui/toast/toast.h"

#include <QtCore/QDir>
#include <QtCore/QFileInfo>
#include <crl/crl_queue.h>

namespace Ayu::Archive {
namespace {

constexpr auto kLimitKey = "hq.archive.limitMiB";

rpl::event_stream<ID> &Clears() {
	static auto clears = rpl::event_stream<ID>();
	return clears;
}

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
	const auto userId = ID(session->userId().bare);
	QueueTask([=] {
		if (limitMiB && AyuDatabase::getAttachmentPaths(userId)) {
			Budget::Enforce(AttachmentRoot(userId), int64(limitMiB) * 1024 * 1024);
		}
	});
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

rpl::producer<> Cleared(not_null<Main::Session*> session) {
	const auto userId = ID(session->userId().bare);
	return Clears().events(
	) | rpl::filter([=](ID id) {
		return id == userId;
	}) | rpl::to_empty;
}

void ClearAccount(not_null<Main::Session*> session, Fn<void()> done) {
	const auto userId = ID(session->userId().bare);
	const auto weak = base::make_weak(session);
	QueueTask([=] {
		const auto cleared = AyuDatabase::clearAccountArchive(userId);
		const auto paths = cleared ? AyuDatabase::getAttachmentPaths(userId) : std::nullopt;
		const auto pruned = paths && Budget::Prune(AttachmentRoot(userId), *paths);
		crl::on_main(weak, [=] {
			if (cleared) {
				auto &data = session->data();
				auto loaded = std::vector<PeerId>();
				const auto collect = [&](not_null<PeerData*> peer) {
					if (!peer->isSecretChat() && data.historyLoaded(peer)) {
						loaded.push_back(peer->id);
					}
				};
				data.enumerateUsers(collect);
				data.enumerateGroups(collect);
				data.enumerateBroadcasts(collect);
				for (const auto id : loaded) {
					if (const auto history = data.historyLoaded(id)) {
						history->destroyDeletedMessages(MsgId());
					}
				}
				Clears().fire_copy(userId);
			}
			if (!pruned) {
				Ui::Toast::Show(tr::lng_attach_failed(tr::now));
			}
			done();
		});
	});
}

void RequestUsage(not_null<Main::Session*> session, Fn<void(Usage)> done) {
	const auto userId = ID(session->userId().bare);
	const auto root = AttachmentRoot(userId);
	const auto limit = LimitMiB(session);
	const auto weak = base::make_weak(session);
	QueueTask([=] {
		const auto paths = AyuDatabase::getAttachmentPaths(userId);
		if (paths) {
			Budget::Prune(root, *paths);
			Budget::Enforce(root, int64(limit) * 1024 * 1024);
		}
		const auto usage = Usage{
			.metadata = MetadataSize(),
			.attachments = Budget::Size(root),
		};
		const auto failed = !paths || !usage.metadata;
		const auto readable = !QFileInfo(root).exists() || QDir(root).isReadable();
		crl::on_main(weak, [=] {
			if (failed || !readable) {
				Ui::Toast::Show(Ayu::ArchiveText(Ayu::ArchivePhrase::Failed));
			}
			if (usage.metadata && readable) {
				done(usage);
			}
		});
	});
}

void PreserveAttachments(
		ID userId,
		int limitMiB,
		std::vector<Attachment> attachments,
		Fn<bool(std::vector<std::string>)> saved) {
	const auto root = AttachmentRoot(userId);
	QueueTask([=, attachments = std::move(attachments), saved = std::move(saved)] {
		if (!AyuDatabase::available()) {
			return;
		}
		auto paths = std::vector<std::string>(attachments.size());
		auto copied = false;
		for (auto i = size_t(0); i != attachments.size(); ++i) {
			const auto &attachment = attachments[i];
			if (attachment.name.isEmpty() || !QDir().mkpath(root)) {
				continue;
			}
			const auto target = Budget::Path(root, attachment.name);
			if (target.isEmpty()) {
				continue;
			}
			if ((!attachment.source.isEmpty() && Budget::Copy(attachment.source, target))
				|| Budget::Copy({}, target, attachment.read ? attachment.read() : QByteArray())) {
				paths[i] = target.toStdString();
				copied = true;
			}
		}
		if (saved(std::move(paths)) && copied && limitMiB) {
			Budget::Enforce(root, int64(limitMiB) * 1024 * 1024);
		}
	});
}

} // namespace Ayu::Archive
