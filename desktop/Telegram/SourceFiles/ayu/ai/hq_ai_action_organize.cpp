#include "ayu/ai/hq_ai_action.h"

#include "ayu/ai/hq_ai_action_organize_logic.h"
#include "ayu/ai/hq_ai_tools.h"
#include "ayu/hq_ghost.h"
#include "dialogs/dialogs_key.h"
#include "ayu/ai/hq_ai_text.h"
#include "apiwrap.h"
#include "data/data_channel.h"
#include "data/data_chat_filters.h"
#include "data/data_folder.h"
#include "data/data_forum.h"
#include "data/data_forum_topic.h"
#include "data/data_replies_list.h"
#include "data/data_premium_limits.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "data/notify/data_notify_settings.h"
#include "history/history.h"
#include "history/history_item.h"
#include "data/data_histories.h"
#include "main/main_session.h"
#include "mtproto/mtproto_response.h"

#include <limits>

namespace HqAi {
namespace {

template <typename T>
QString Pack(const T &object) {
	auto buffer = mtpBuffer();
	object.write(buffer);
	return QString::fromLatin1(QByteArray(reinterpret_cast<const char*>(buffer.data()),
		buffer.size() * sizeof(mtpPrime)).toBase64());
}

template <typename T>
T Unpack(const QString &text) {
	const auto bytes = QByteArray::fromBase64(text.toLatin1());
	auto buffer = mtpBuffer(bytes.size() / sizeof(mtpPrime));
	memcpy(buffer.data(), bytes.data(), bytes.size());
	const auto *from = buffer.data();
	const auto end = from + buffer.size();
	auto object = T();
	if (!object.read(from, end) || from != end) {
		return T();
	}
	return object;
}

QString Key(History *history) {
	return QString::number(history->peer->id.value);
}

QJsonObject PeerState(History *history, const QString &change) {
	if (change == u"archive"_q || change == u"unarchive"_q) {
		return {{"archive", history->folder() != nullptr}, {"pinned", history->isPinnedDialog(0)}};
	} else if (change == u"mute"_q || change == u"unmute"_q) {
		return {{"notify", Pack(history->peer->notify().serialize())}};
	} else if (change == u"pin"_q || change == u"unpin"_q) {
		return {{"pinned", history->isPinnedDialog(0)},
			{"folder", history->folder() ? history->folder()->id() : 0}};
	} else if (change == u"mark_unread"_q) {
		return {{"unread", history->unreadMark()}};
	} else if (change == u"ghost_on"_q || change == u"ghost_off"_q) {
		const auto rules = AyuGhost::Get(history->peer);
		return {{"read", int(rules.read)}, {"typing", int(rules.typing)},
			{"stories", int(rules.stories)}};
	}
	return {};
}

QJsonArray PinOrder(Main::Session *session, Data::Folder *folder) {
	auto order = QJsonArray();
	for (const auto &key : session->data().pinnedChatsOrder(folder)) {
		if (const auto history = key.history()) {
			if (Allowed(history)) order.append(Key(history));
		} else if (const auto folder = key.folder()) {
			order.append(u"folder:"_q + QString::number(folder->id()));
		}
	}
	return order;
}

bool CanRestorePins(Main::Session *session, Data::Folder *folder) {
	return ranges::all_of(session->data().pinnedChatsOrder(folder), [](Dialogs::Key key) {
		return !key.history() || Allowed(key.history());
	});
}

bool CanChangePins(
		Main::Session *session,
		const std::vector<History*> &chats) {
	return ranges::all_of(chats, [&](History *history) {
		return CanRestorePins(session, history->folder());
	});
}

QJsonObject PinOrders(Main::Session *session, const std::vector<History*> &chats) {
	auto result = QJsonObject();
	for (const auto history : chats) {
		const auto folder = history->folder();
		result.insert(QString::number(folder ? folder->id() : 0), PinOrder(session, folder));
	}
	return result;
}

QJsonObject SelectedPinOrders(const QJsonObject &orders, const QJsonObject &current) {
	auto result = QJsonObject();
	for (auto i = current.begin(); i != current.end(); ++i) result.insert(i.key(), orders[i.key()]);
	return result;
}

const Data::ChatFilter *FindFilter(Main::Session *session, int id) {
	for (const auto &filter : session->data().chatsFilters().list()) {
		if (filter.id() == id) return &filter;
	}
	return nullptr;
}

QJsonObject FilterState(const Data::ChatFilter *filter) {
	return filter ? QJsonObject{{"filter", Pack(filter->tl())}} : QJsonObject();
}

void ApplyNotify(Main::Session *session, History *history,
		const MTPinputPeerNotifySettings &input) {
	const auto &d = input.data();
	session->data().notifySettings().apply(history->peer, MTP_peerNotifySettings(
		MTP_flags((d.vshow_previews() ? MTPDpeerNotifySettings::Flag::f_show_previews : MTPDpeerNotifySettings::Flags())
			| (d.vsilent() ? MTPDpeerNotifySettings::Flag::f_silent : MTPDpeerNotifySettings::Flags())
			| (d.vmute_until() ? MTPDpeerNotifySettings::Flag::f_mute_until : MTPDpeerNotifySettings::Flags())
			| (d.vsound() ? MTPDpeerNotifySettings::Flag::f_other_sound : MTPDpeerNotifySettings::Flags())
			| (d.vstories_muted() ? MTPDpeerNotifySettings::Flag::f_stories_muted : MTPDpeerNotifySettings::Flags())
			| (d.vstories_hide_sender() ? MTPDpeerNotifySettings::Flag::f_stories_hide_sender : MTPDpeerNotifySettings::Flags())
			| (d.vstories_sound() ? MTPDpeerNotifySettings::Flag::f_stories_other_sound : MTPDpeerNotifySettings::Flags())),
		(d.vshow_previews() ? *d.vshow_previews() : MTPBool(MTP_boolTrue())),
		(d.vsilent() ? *d.vsilent() : MTPBool(MTP_boolFalse())), (d.vmute_until() ? *d.vmute_until() : MTP_int(0)),
		MTPNotificationSound(), MTPNotificationSound(),
		(d.vsound() ? *d.vsound() : MTPNotificationSound(MTP_notificationSoundDefault())),
		(d.vstories_muted() ? *d.vstories_muted() : MTPBool(MTP_boolFalse())),
		(d.vstories_hide_sender() ? *d.vstories_hide_sender() : MTPBool(MTP_boolFalse())),
		MTPNotificationSound(), MTPNotificationSound(),
		(d.vstories_sound() ? *d.vstories_sound() : MTPNotificationSound(MTP_notificationSoundDefault()))));
}

QString OrganizeLimitProblem(ActionCard &card, const QString &reason, qsizetype excess,
		int limit, const QString &folder = {}) {
	card.detail = folder.isEmpty()
		? Text("Chats that do not fit — %1. This list allows at most %2 chats.",
			"Не помещается чатов — %1. В этом списке можно выбрать не больше %2.").arg(excess).arg(limit)
		: Text("Chats that do not fit in folder “%1” — %2. This account allows %3 chats per folder.",
			"В папку «%1» не помещается чатов — %2. Этот аккаунт разрешает до %3 чатов в папке.")
			.arg(folder).arg(excess).arg(limit);
	return reason + u", "_q + QString::number(excess) + u" chats do not fit, limit "_q + QString::number(limit);
}

struct PinUndo : std::enable_shared_from_this<PinUndo> {
	Main::Session *session;
	QJsonObject orders;
	QJsonObject expected;
	ActionDone done;
	QStringList folders;
	int index = 0;

	void next() {
		if (index == folders.size()) {
			done({true, Text("Restored", "Возвращено"), {}, {}});
			return;
		}
		const auto self = shared_from_this();
		const auto key = folders[index++];
		const auto folderId = key.toInt();
		const auto folder = folderId ? session->data().folder(folderId).get() : nullptr;
		if (!CanRestorePins(session, folder) || expected.value(key).toArray() != PinOrder(session, folder)) {
			done({false, {}, "changed"});
			return;
		}
		auto peers = QVector<MTPInputDialogPeer>();
		auto local = QVector<MTPDialogPeer>();
		for (const auto &id : orders[key].toArray()) {
			if (id.toString().startsWith(u"folder:"_q)) {
				const auto nestedFolderId = id.toString().mid(7).toInt();
				peers.push_back(MTP_inputDialogPeerFolder(MTP_int(nestedFolderId)));
				local.push_back(MTP_dialogPeerFolder(MTP_int(nestedFolderId)));
				continue;
			}
			const auto history = session->data().historyLoaded(PeerId(id.toString().toULongLong()));
			if (!Allowed(history) || !history->folderKnown() || history->folder() != folder) {
				done({false, {}, "changed"});
				return;
			}
			const auto channel = history->peer->asChannel();
			peers.push_back(channel && channel->isCommunity()
				? MTPInputDialogPeer(MTP_inputDialogPeerCommunity(channel->inputChannel()))
				: MTPInputDialogPeer(MTP_inputDialogPeer(history->peer->input())));
			local.push_back(channel && channel->isCommunity()
				? MTPDialogPeer(MTP_dialogPeerCommunity(MTP_long(peerToChannel(channel->id).bare)))
				: MTPDialogPeer(MTP_dialogPeer(peerToMTP(history->peer->id))));
		}
		session->api().request(MTPmessages_ReorderPinnedDialogs(
			MTP_flags(MTPmessages_ReorderPinnedDialogs::Flag::f_force),
			MTP_int(folderId), MTP_vector(peers)))
			.done([self, folderId, local, key](const MTPBool &result) {
				if (!mtpIsTrue(result)) { self->done({false, {}, "pin restore rejected"}); return; }
				const auto folder = folderId ? self->session->data().folder(folderId).get() : nullptr;
				const auto current = PinOrder(self->session, folder);
				if (!CanRestorePins(self->session, folder)
					|| (current != self->expected.value(key).toArray()
						&& current != self->orders.value(key).toArray())) {
					self->done({false, {}, "changed"});
					return;
				}
				self->session->data().applyPinnedChats(folder, local);
				self->session->data().notifyPinnedDialogsOrderUpdated();
				self->next();
			}).fail([self](const MTP::Error &) {
				self->done({false, {}, "pin restore rejected"});
			}).send();
	}
};

struct Job : std::enable_shared_from_this<Job> {
	Main::Session *session;
	ActionCard card;
	ActionDone done;
	std::shared_ptr<PinUndo> restore;
	QJsonObject before;
	QJsonObject expected;
	int index = 0;

	void fail(QString reason) {
		auto undo = QJsonObject{{"before", before}, {"expected", expected}};
		if (card.args["change"] == u"pin"_q || card.args["change"] == u"unpin"_q) {
			undo.insert("pin_before", SelectedPinOrders(card.snapshot["pin_orders"].toObject(),
				PinOrders(session, card.chats)));
			undo.insert("pin_expected", PinOrders(session, card.chats));
		}
		done({false, {}, std::move(reason), card.undo.isEmpty() && !expected.empty()
			? undo : QJsonObject()});
	}
	void next() {
		if (index == int(card.chats.size())) {
			if (restore) {
				restore->done = std::move(done);
				restore->next();
				return;
			}
			auto undo = QJsonObject{{"before", before}, {"expected", expected}};
			if (card.args["change"] == u"pin"_q || card.args["change"] == u"unpin"_q) {
				undo.insert("pin_before", SelectedPinOrders(card.snapshot["pin_orders"].toObject(),
					PinOrders(session, card.chats)));
				undo.insert("pin_expected", PinOrders(session, card.chats));
			}
			done({true, Text("Done", "Готово"), {}, card.undo.isEmpty()
				&& card.args["change"] != u"mark_read"_q
				? undo : QJsonObject()});
			return;
		}
		const auto self = shared_from_this();
		const auto history = card.chats[index++];
		if (!Allowed(history)) { fail("changed"); return; }
		const auto key = Key(history);
		const auto change = card.args["change"].toString();
		const auto undoing = !card.undo.isEmpty();
		const auto prior = (undoing ? card.undo["before"].toObject()
			: card.snapshot["peers"].toObject())[key].toObject();
		if (undoing && !OrganizeUndoMatches(card.undo["expected"].toObject()[key].toObject(),
				PeerState(history, change))) { fail("changed"); return; }
		if (!undoing && !OrganizeUndoMatches(prior, PeerState(history, change))) {
			fail("changed");
			return;
		}
		before.insert(key, prior);
		const auto failed = [self](const MTP::Error &) { self->fail("telegram rejected request"); };
		if (change == u"ghost_on"_q || change == u"ghost_off"_q) {
			const auto enabled = change == u"ghost_on"_q;
			const auto rule = enabled ? AyuGhost::Rule::Enabled : AyuGhost::Rule::Disabled;
			const auto target = undoing ? AyuGhost::ChatRules{
				AyuGhost::Rule(prior["read"].toInt()), AyuGhost::Rule(prior["typing"].toInt()),
				AyuGhost::Rule(prior["stories"].toInt()) } : AyuGhost::ChatRules{rule, rule, rule};
			AyuGhost::Set(history->peer, target);
			expected.insert(key, PeerState(history, change));
			next();
		} else if (change == u"mark_unread"_q) {
			const auto unread = undoing ? prior["unread"].toBool() : true;
			session->api().request(MTPmessages_MarkDialogUnread(
				MTP_flags(unread ? MTPmessages_MarkDialogUnread::Flag::f_unread
					: MTPmessages_MarkDialogUnread::Flags()), MTPInputPeer(),
				MTP_inputDialogPeer(history->peer->input())))
				.done([self, history, key, unread](const MTPBool &result) {
					if (!mtpIsTrue(result)) { self->fail("unread mark rejected"); return; }
					history->setUnreadMark(unread);
					self->expected.insert(key, PeerState(history, u"mark_unread"_q));
					self->next();
				}).fail(failed).send();
		} else if (change == u"pin"_q || change == u"unpin"_q) {
			const auto pin = undoing ? prior["pinned"].toBool() : change == u"pin"_q;
			if (pin && !history->isPinnedDialog(0) && !session->data().pinnedCanPin(history)) {
				fail("pinned limit reached"); return;
			}
			const auto channel = history->peer->asChannel();
			const auto peer = (channel && channel->isCommunity())
				? MTPInputDialogPeer(MTP_inputDialogPeerCommunity(channel->inputChannel()))
				: MTPInputDialogPeer(MTP_inputDialogPeer(history->peer->input()));
			session->api().request(MTPmessages_ToggleDialogPin(
				MTP_flags(pin ? MTPmessages_ToggleDialogPin::Flag::f_pinned
					: MTPmessages_ToggleDialogPin::Flags()), peer))
				.done([self, history, key, pin](const MTPBool &result) {
					if (!mtpIsTrue(result)) { self->fail("pin rejected"); return; }
					self->session->data().setChatPinned(history, 0, pin);
					self->session->data().notifyPinnedDialogsOrderUpdated();
					self->expected.insert(key, PeerState(history, u"pin"_q));
					self->next();
				}).fail(failed).send();
		} else if (change == u"archive"_q || change == u"unarchive"_q) {
			const auto archive = undoing ? prior["archive"].toBool() : change == u"archive"_q;
			session->api().request(MTPfolders_EditPeerFolders(MTP_vector<MTPInputFolderPeer>({
				MTP_inputFolderPeer(history->peer->input(), MTP_int(archive ? 1 : 0))
			}))).done([self, history, key, archive](const MTPUpdates &updates) {
				self->session->api().applyUpdates(updates);
				if (archive) history->setFolder(self->session->data().folder(1));
				else history->clearFolder();
				self->expected.insert(key, PeerState(history, self->card.args["change"].toString()));
				self->next();
			}).fail(failed).send();
		} else if (change == u"mute"_q || change == u"unmute"_q) {
			auto target = Unpack<MTPinputPeerNotifySettings>(prior["notify"].toString());
			if (!undoing) {
				const auto until = card.args["until"].isNull() ? std::numeric_limits<int>::max()
					: int(card.at.toSecsSinceEpoch());
				const auto &d = target.data();
				target = MTP_inputPeerNotifySettings(MTP_flags(d.vflags().v | MTPDinputPeerNotifySettings::Flag::f_mute_until),
					(d.vshow_previews() ? *d.vshow_previews() : MTPBool(MTP_boolTrue())), (d.vsilent() ? *d.vsilent() : MTPBool(MTP_boolFalse())),
					MTP_int(change == u"unmute"_q ? 0 : until), (d.vsound() ? *d.vsound() : MTPNotificationSound(MTP_notificationSoundDefault())),
					(d.vstories_muted() ? *d.vstories_muted() : MTPBool(MTP_boolFalse())), (d.vstories_hide_sender() ? *d.vstories_hide_sender() : MTPBool(MTP_boolFalse())),
					(d.vstories_sound() ? *d.vstories_sound() : MTPNotificationSound(MTP_notificationSoundDefault())));
			}
			session->api().request(MTPaccount_UpdateNotifySettings(
				MTP_inputNotifyPeer(history->peer->input()), target)).done([self, history, key, target](const MTPBool &result) {
				if (!mtpIsTrue(result)) {
					self->fail("notification settings rejected");
					return;
				}
				ApplyNotify(self->session, history, target);
				self->expected.insert(key, PeerState(history, self->card.args["change"].toString()));
				self->next();
			}).fail(failed).send();
		} else {
			const auto max = std::numeric_limits<int>::max();
			const auto last = history->lastServerMessage();
			const auto readTill = last ? last->id : MsgId();
			const auto finished = [self, history, readTill] {
				if (const auto forum = history->peer->forum(); forum && readTill) {
					forum->enumerateTopics([=](not_null<Data::ForumTopic*> topic) {
						const auto last = topic->lastKnownServerMessageId();
						topic->replies()->setInboxReadTill(std::min(last, readTill),
							last <= readTill ? std::optional<int>(0) : std::nullopt);
					});
				}
				if (readTill) {
					history->inboxRead(readTill);
				} else {
					self->session->data().histories().requestDialogEntry(history);
				}
				self->session->api().request(MTPmessages_MarkDialogUnread(
					MTP_flags(0), MTPInputPeer(), MTP_inputDialogPeer(history->peer->input())))
					.done([self, history](const MTPBool &result) {
						if (!mtpIsTrue(result)) {
							self->fail("unread mark rejected");
							return;
						}
						history->setUnreadMark(false);
						self->next();
					})
					.fail([self](const MTP::Error &) { self->fail("telegram rejected request"); }).send();
			};
			if (const auto channel = history->peer->asChannel()) {
				session->api().request(MTPchannels_ReadHistory(channel->inputChannel(), MTP_int(max)))
					.done([self, finished](const MTPBool &result) {
						if (mtpIsTrue(result)) {
							finished();
						} else {
							self->fail("mark read rejected");
						}
					}).fail(failed).send();
			} else {
				session->api().request(MTPmessages_ReadHistory(history->peer->input(), MTP_int(max)))
					.done([self, history, finished](const MTPmessages_AffectedMessages &result) {
						self->session->api().applyAffectedMessages(history->peer, result);
						finished();
					}).fail(failed).send();
			}
		}
	}
};

} // namespace

QString PrepareOrganize(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	const auto args = card.args;
	const auto change = args["change"].toString();
	if (args.keys().size() != 4 || !args["chats"].isArray() || !args["change"].isString()
		|| !(args["until"].isNull() || args["until"].isString())
		|| !(args["folder"].isNull() || args["folder"].isString())
		|| !QStringList{"mark_read", "mark_unread", "archive", "unarchive", "mute", "unmute", "add_to_folder",
			"remove_from_folder", "pin", "unpin", "ghost_on", "ghost_off"}.contains(change)) {
		return "invalid arguments";
	}
	const auto chats = args["chats"].toArray();
	card.detail.clear();
	if (chats.empty()) return "invalid chats";
	if (!OrganizeCardSizeValid(chats.size())) {
		return OrganizeLimitProblem(card, u"card chat limit reached"_q,
			OrganizeChatExcess(chats.size(), kOrganizeCardLimit), kOrganizeCardLimit);
	}
	card.chats.clear();
	card.lines.clear();
	auto peers = QJsonObject();
	for (const auto &value : chats) {
		const auto history = value.toString() == u"me"_q
			? session->data().history(session->user()).get()
			: labels.history(value.toString());
		if (!history || !Allowed(history) || &history->session() != session) return "unavailable chat";
		if (std::find(card.chats.begin(), card.chats.end(), history) != card.chats.end()) return "duplicate chat";
		if ((change == u"archive"_q || change == u"unarchive"_q
			|| change == u"pin"_q || change == u"unpin"_q) && !history->folderKnown()) return "chat state unavailable";
		if ((change == u"mute"_q || change == u"unmute"_q) && history->peer->notify().settingsUnknown()) return "notification settings unavailable";
		card.chats.push_back(history);
		peers.insert(Key(history), PeerState(history, change));
	}
	card.at = {};
	if (change == u"mute"_q && args["until"].isString()) {
		card.at = QDateTime::fromString(args["until"].toString(), u"yyyy-MM-dd'T'HH:mm"_q);
		if (!card.at.isValid() || card.at <= QDateTime::currentDateTime()
			|| card.at.toSecsSinceEpoch() > std::numeric_limits<int>::max()) return "invalid time";
	}
	card.snapshot = {{"peers", peers}};
	if (change == u"archive"_q || change == u"unarchive"_q) {
		for (const auto history : card.chats) {
			if (!history->isPinnedDialog(0) || bool(history->folder()) == (change == u"archive"_q)) continue;
			if (!CanRestorePins(session, history->folder())) return u"changed"_q;
			card.snapshot.insert("archive_pins", PinOrder(session, history->folder()));
			break;
		}
	}
	if (change == u"pin"_q || change == u"unpin"_q) {
		if (!CanChangePins(session, card.chats)) {
			return u"changed"_q;
		}
		card.snapshot.insert("pin_orders", PinOrders(session, card.chats));
		if (change == u"pin"_q) {
			for (const auto history : card.chats) {
				auto selected = QJsonArray();
				for (const auto selectedChat : card.chats) {
					if (selectedChat->folder() == history->folder()) selected.append(Key(selectedChat));
				}
				const auto maximum = session->data().pinnedChatsLimit(history->folder());
				if (const auto excess = OrganizePinExcess(PinOrder(session, history->folder()), selected, maximum)) {
					return OrganizeLimitProblem(card, u"pinned limit reached"_q, excess, maximum);
				}
			}
		}
	}
	card.title = change == u"mark_read"_q ? Text("Mark chats as read", "Отметить чаты прочитанными")
		: change == u"archive"_q ? Text("Move to archive", "Убрать в архив")
		: change == u"unarchive"_q ? Text("Move out of archive", "Вернуть из архива")
		: change == u"mute"_q ? Text("Mute chats", "Выключить звук")
		: change == u"unmute"_q ? Text("Unmute chats", "Включить звук")
		: change == u"mark_unread"_q ? Text("Mark chats as unread", "Отметить чаты непрочитанными")
		: change == u"pin"_q ? Text("Pin chats", "Закрепить чаты")
		: change == u"unpin"_q ? Text("Unpin chats", "Открепить чаты")
		: change == u"ghost_on"_q ? Text("Turn ghost mode on", "Включить призрак для чатов")
		: change == u"ghost_off"_q ? Text("Turn ghost mode off", "Выключить призрак для чатов")
		: change == u"remove_from_folder"_q ? Text("Remove from folder", "Убрать из папки")
		: Text("Add to folder", "Добавить в папку");
	if (change == u"mark_read"_q) {
		const auto n = int(card.chats.size());
		const auto one = n % 10 == 1 && n % 100 != 11;
		const auto few = n % 10 >= 2 && n % 10 <= 4 && (n % 100 < 12 || n % 100 > 14);
		card.title = (Ayu::UseRussian()
			? one ? u"Отметить прочитанным %1 чат"_q : few
			? u"Отметить прочитанными %1 чата"_q : u"Отметить прочитанными %1 чатов"_q
			: n == 1 ? u"Mark %1 chat as read"_q : u"Mark %1 chats as read"_q).arg(n);
	}
	if (change == u"mute"_q && card.at.isValid()) card.title += Text(" until ", " до ") + card.at.toString(u"dd.MM HH:mm"_q);
	if (change != u"add_to_folder"_q && change != u"remove_from_folder"_q) return {};
	const auto title = args["folder"].toString().trimmed();
	card.args["folder"] = title;
	if (title.isEmpty()) return "invalid folder";
	const auto &filters = session->data().chatsFilters();
	if (!filters.loaded()) return "folders unavailable";
	const auto &list = filters.list();
	const auto found = std::find_if(list.begin(), list.end(), [&](const auto &filter) {
		return filter.id() && filter.titleText().text.compare(title, Qt::CaseInsensitive) == 0;
	});
	if (found == list.end() && (title.size() > 12 || ToolText(title) != title)) return "invalid folder";
	if (found == list.end() && change == u"remove_from_folder"_q) return "folder not found";
	const auto limits = Data::PremiumLimits(session);
	if (found == list.end() && int(list.size()) - 1 >= limits.dialogFiltersCurrent()) return "folder limit reached";
	const auto filter = (found == list.end())
		? Data::ChatFilter()
		: found->withoutSecretChats();
	if (filter.chatlist() || filter.hasMyLinks()) return "shared folder unsupported";
	for (const auto history : filter.pinned()) {
		if (!Allowed(history)) return "folder unavailable";
	}
	auto always = filter.always();
	for (const auto history : card.chats) always.insert(history);
	if (change == u"remove_from_folder"_q) {
		auto never = filter.never();
		for (const auto history : card.chats) never.insert(history);
		if (const auto excess = OrganizeChatExcess(never.size(), limits.dialogFiltersChatsCurrent())) {
			return OrganizeLimitProblem(card, u"folder chat limit reached"_q,
				excess, limits.dialogFiltersChatsCurrent(), title);
		}
	}
	if (change == u"add_to_folder"_q) {
		if (const auto excess = OrganizeChatExcess(always.size(), limits.dialogFiltersChatsCurrent())) {
			return OrganizeLimitProblem(card, u"folder chat limit reached"_q,
				excess, limits.dialogFiltersChatsCurrent(), title);
		}
	}
	card.snapshot.insert("folder", FilterState(found == list.end() ? nullptr : &*found));
	card.snapshot.insert("folder_id", found == list.end() ? 0 : found->id());
	card.title += Text(" “%1”", " «%1»").arg(title);
	if (found == list.end()) card.detail = Text("Folder “%1” does not exist. I will create it.", "Папки «%1» ещё нет, создам.").arg(title);
	return {};
}

void SubmitOrganize(Main::Session *session, ActionCard card, ActionDone done) {
	if (card.chats.empty()) { done({false, {}, "no chats selected"}); return; }
	for (const auto history : card.chats) {
		if (!history || !Allowed(history) || &history->session() != session) {
			done({false, {}, "changed"});
			return;
		}
	}
	const auto change = card.args["change"].toString();
	if (change != u"add_to_folder"_q && change != u"remove_from_folder"_q) {
		if (change == u"pin"_q || change == u"unpin"_q) {
			if (!CanChangePins(session, card.chats)) {
				done({ false, {}, u"changed"_q });
				return;
			}
			const auto currentOrders = PinOrders(session, card.chats);
			const auto expectedOrders = card.undo.empty() ? card.snapshot["pin_orders"].toObject()
				: card.undo["pin_expected"].toObject();
			if (!OrganizePinOrdersMatch(expectedOrders, currentOrders)) { done({false, {}, "changed"}); return; }
		}
		auto orders = card.undo.value("pin_before").toObject();
		auto expected = card.undo.value("pin_expected").toObject();
		if (!card.undo.empty()) {
			auto current = QJsonObject();
			auto selected = QStringList();
			for (const auto history : card.chats) {
				selected.push_back(Key(history));
				current.insert(Key(history), PeerState(history, change));
			}
			if (!OrganizeUndoCanApply(card.undo["expected"].toObject(), current, selected)) {
				done({false, {}, "changed"});
				return;
			}
			const auto pins = card.snapshot.value("archive_pins").toArray();
			const auto remaining = OrganizeRemainingPins(pins, selected);
			if (pins != remaining) {
				const auto key = change == u"archive"_q ? u"0"_q : u"1"_q;
				orders.insert(key, pins);
				expected.insert(key, remaining);
			}
		}
		auto restore = std::shared_ptr<PinUndo>();
		if (!orders.empty()) {
			for (auto i = orders.begin(); i != orders.end(); ++i) {
				const auto folder = i.key().toInt() ? session->data().folder(i.key().toInt()).get() : nullptr;
				if (!CanRestorePins(session, folder) || expected.value(i.key()).toArray() != PinOrder(session, folder)) {
					done({false, {}, "changed"});
					return;
				}
				if (i.value().toArray().size() > session->data().pinnedChatsLimit(folder)) {
					done({false, {}, "pinned limit reached"}); return;
				}
			}
			restore = std::make_shared<PinUndo>();
			restore->session = session;
			restore->orders = orders;
			restore->expected = expected;
			restore->folders = orders.keys();
			if (change == u"pin"_q || change == u"unpin"_q) {
				restore->done = std::move(done);
				restore->next();
				return;
			}
		}
		auto job = std::make_shared<Job>();
		job->restore = std::move(restore);
		job->session = session;
		job->card = std::move(card);
		job->done = std::move(done);
		job->next();
		return;
	}
	const auto undoing = !card.undo.isEmpty();
	auto id = undoing ? card.undo["id"].toInt() : card.snapshot["folder_id"].toInt();
	const auto current = id ? FindFilter(session, id) : nullptr;
	const auto expected = undoing ? card.undo["expected"].toObject() : card.snapshot["folder"].toObject();
	const auto before = undoing ? card.undo["before"].toObject() : expected;
	const auto remove = undoing && before.empty();
	if (current && ranges::any_of(current->pinned(), [=](History *history) {
		return history->peer->isSecretChat() ? remove : !Allowed(history);
	})) {
		done({false, {}, "changed"});
		return;
	}
	if (!OrganizeUndoMatches(expected, FilterState(current))) { done({false, {}, "changed"}); return; }
	auto filter = current ? current->withoutSecretChats() : Data::ChatFilter();
	if (undoing && !before.empty()) {
		filter = Data::ChatFilter::FromTL(Unpack<MTPDialogFilter>(before["filter"].toString()), &session->data());
	} else if (!undoing) {
		if (!id) {
			id = 2;
			while (FindFilter(session, id)) ++id;
			filter = Data::ChatFilter(id, {{card.args["folder"].toString()}, false}, {}, {}, {}, {}, {}, {});
		}
		auto always = filter.always();
		auto never = filter.never();
		for (const auto history : card.chats) {
			if (!Allowed(history)) { done({false, {}, "changed"}); return; }
			if (change == u"remove_from_folder"_q) {
				always.remove(history);
				never.insert(history);
			} else {
				always.insert(history);
				never.remove(history);
			}
		}
		filter = Data::ChatFilter(id, filter.title(), filter.iconEmoji(), filter.colorIndex(), filter.flags(),
			std::move(always), [&] {
				auto pinned = filter.pinned();
				if (change == u"remove_from_folder"_q) {
					std::erase_if(pinned, [&](auto history) {
						return ranges::contains(card.chats, history.get());
					});
				}
				return pinned;
			}(), std::move(never));
	}
	session->api().request(MTPmessages_UpdateDialogFilter(
		MTP_flags(remove ? MTPmessages_UpdateDialogFilter::Flags() : MTPmessages_UpdateDialogFilter::Flag::f_filter),
		MTP_int(id), remove ? MTPDialogFilter() : filter.tl()
	)).done([=](const MTPBool &result) mutable {
		if (!mtpIsTrue(result)) {
			done({false, {}, "folder update rejected"});
			return;
		}
		if (remove) session->data().chatsFilters().remove(id);
		else session->data().chatsFilters().setFromServer(filter);
		done({true, Text("Done", "Готово"), {}, undoing ? QJsonObject()
			: QJsonObject{{"id", id}, {"before", before}, {"expected", FilterState(&filter)}}});
	}).fail([done](const MTP::Error &) { done({false, {}, "folder update rejected"}); }).send();
}

} // namespace HqAi
