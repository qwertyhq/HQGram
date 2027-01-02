#include "ayu/ai/hq_ai_action.h"

#include "apiwrap.h"
#include "ayu/ai/hq_ai_tools.h"
#include "ayu/ai/hq_ai_action_organize_logic.h"
#include "ayu/ai/hq_ai_text.h"
#include "data/data_chat_filters.h"
#include "data/data_premium_limits.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "main/main_session.h"
#include "ui/emoji_config.h"
#include "mtproto/mtproto_response.h"

#include <algorithm>
#include <cstring>
#include <optional>

namespace HqAi {
namespace {

QString PackFolder(const Data::ChatFilter &filter) {
	auto buffer = mtpBuffer();
	filter.tl().write(buffer);
	return QString::fromLatin1(QByteArray(reinterpret_cast<const char*>(buffer.data()),
		buffer.size() * sizeof(mtpPrime)).toBase64());
}

std::optional<MTPDialogFilter> UnpackFolder(const QString &value) {
	const auto decoded = QByteArray::fromBase64Encoding(value.toLatin1(),
		QByteArray::AbortOnBase64DecodingErrors);
	if (!decoded || decoded.decoded.isEmpty() || decoded.decoded.size() % sizeof(mtpPrime)) {
		return std::nullopt;
	}
	auto buffer = mtpBuffer(decoded.decoded.size() / sizeof(mtpPrime));
	memcpy(buffer.data(), decoded.decoded.constData(), decoded.decoded.size());
	const auto *from = buffer.data();
	const auto end = from + buffer.size();
	auto result = MTPDialogFilter();
	if (!result.read(from, end) || from != end) {
		return std::nullopt;
	}
	return result;
}

const Data::ChatFilter *FolderById(Main::Session *session, int id) {
	const auto &list = session->data().chatsFilters().list();
	const auto i = std::find_if(list.begin(), list.end(), [=](const auto &filter) {
		return filter.id() == id;
	});
	return i == list.end() ? nullptr : &*i;
}

QString FolderState(Main::Session *session, int id) {
	const auto filter = FolderById(session, id);
	return filter ? PackFolder(*filter) : QString();
}

QJsonArray FolderOrder(Main::Session *session) {
	auto result = QJsonArray();
	for (const auto &filter : session->data().chatsFilters().list()) {
		result.append(filter.id());
	}
	return result;
}

QJsonArray UpdatedOrder(QJsonArray order, int id, bool remove) {
	for (auto i = 0; i != order.size(); ++i) {
		if (order[i].toInt() == id) {
			if (remove) {
				order.removeAt(i);
			}
			return order;
		}
	}
	if (!remove) {
		order.append(id);
	}
	return order;
}

bool FolderAllowed(const Data::ChatFilter &filter, bool removing = false) {
	return filter.id() && !filter.chatlist() && !filter.hasMyLinks()
		&& std::all_of(filter.pinned().begin(), filter.pinned().end(), [=](History *history) {
			return history->peer->isSecretChat() ? !removing : Allowed(history);
		});
}

bool ChatsAllowed(Main::Session *session, const std::vector<History*> &chats) {
	return std::all_of(chats.begin(), chats.end(), [=](History *history) {
		return Allowed(history) && &history->session() == session;
	});
}

bool CanAddFolder(Main::Session *session) {
	auto count = 0;
	for (const auto &filter : session->data().chatsFilters().list()) {
		count += filter.id() != 0;
	}
	return count < Data::PremiumLimits(session).dialogFiltersCurrent();
}

bool ValidFolderName(const QString &name, bool creating) {
	return !name.isEmpty() && (!creating || name.size() <= 12)
		&& ToolMessageText(name) == name;
}

QString FolderProblem(ActionCard &card, QString reason, QString detail) {
	card.detail = std::move(detail);
	return reason;
}

QString FolderChatLimitText(const QString &name, qsizetype count, int limit) {
	return Text("Chats that do not fit in folder “%1” — %2. This account allows %3 chats per folder.",
		"В папку «%1» не помещается чатов — %2. Этот аккаунт разрешает до %3 чатов в папке.")
		.arg(name).arg(OrganizeChatExcess(count, limit)).arg(limit);
}

QString FolderChatLimitReason(qsizetype count, int limit) {
	return u"folder chat limit reached, %1 chats do not fit, limit %2"_q
		.arg(OrganizeChatExcess(count, limit)).arg(limit);
}

QString PrepareArrangement(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	card.snapshot = {};
	const auto requested = card.args["folders"];
	if (card.args.size() != 1 || !requested.isArray()
		|| requested.toArray().isEmpty() || requested.toArray().size() > 10) {
		return u"invalid arguments"_q;
	}
	if (!session->data().chatsFilters().loaded()) {
		return u"folders unavailable"_q;
	}
	card.chats.clear();
	card.sources.clear();
	card.lines.clear();
	card.detail.clear();
	auto plans = QJsonArray();
	auto names = QStringList();
	auto usedIds = QSet<int>();
	auto creating = 0;
	const auto limits = Data::PremiumLimits(session);
	for (const auto &value : requested.toArray()) {
		const auto args = value.toObject();
		if (!value.isObject() || args.size() != 3 || !args["name"].isString()
			|| !(args["emoji"].isNull() || args["emoji"].isString())
			|| !args["chats"].isArray() || args["chats"].toArray().isEmpty()) {
			return u"invalid folder arguments"_q;
		}
		const auto name = args["name"].toString().trimmed();
		auto existing = static_cast<const Data::ChatFilter*>(nullptr);
		for (const auto &filter : session->data().chatsFilters().list()) {
			if (filter.id() && filter.titleText().text.compare(name, Qt::CaseInsensitive) == 0) {
				if (existing) {
					return FolderProblem(card, u"ambiguous folder"_q,
						Text("Several folders are named “%1”. Choose another name.",
							"Есть несколько папок «%1». Выберите другое имя.").arg(name));
				}
				existing = &filter;
			}
		}
		if (!existing && !ValidFolderName(name, true)) {
			return FolderProblem(card, u"invalid folder name"_q,
				Text("Folder names must be from 1 to 12 characters.",
					"Имя папки должно быть от 1 до 12 знаков."));
		} else if (names.contains(name, Qt::CaseInsensitive)) {
			return FolderProblem(card, u"duplicate folder name"_q,
				Text("The folder name “%1” appears twice.", "Имя папки «%1» повторяется.").arg(name));
		}
		names.push_back(name);
		const auto emoji = args["emoji"].toString();

		if (existing && !FolderAllowed(*existing)) {
			return FolderProblem(card, u"folder unavailable"_q,
				Text("Folder “%1” is unavailable to the assistant.",
					"Папка «%1» недоступна помощнику.").arg(name));
		}
		auto emojiLength = 0;
		if (!existing && !args["emoji"].isNull()
			&& (!Ui::Emoji::Find(QStringView(emoji), &emojiLength) || emojiLength != emoji.size())) {
			return FolderProblem(card, u"invalid emoji"_q,
				Text("Choose one ordinary emoji for “%1”.", "Выберите один обычный эмодзи для «%1».").arg(name));
		}
		auto id = existing ? int(existing->id()) : 2;
		while (!existing && (FolderById(session, id) || usedIds.contains(id))) {
			++id;
		}
		usedIds.insert(id);
		creating += !existing;
		auto original = existing
			? existing->withoutSecretChats()
			: Data::ChatFilter(id, {{name}, false}, {}, {}, {}, {}, {}, {});
		auto always = original.always();
		auto never = original.never();
		auto chosen = std::vector<History*>();
		for (const auto &label : args["chats"].toArray()) {
			const auto history = label.isString() ? label.toString() == u"me"_q
				? session->data().history(session->user()).get()
				: labels.history(label.toString()) : nullptr;
			if (!Allowed(history) || &history->session() != session) {
				return FolderProblem(card, u"unavailable chat label"_q,
					Text("A chat in “%1” is unavailable. Find the chats again.",
						"Один из чатов в «%1» недоступен. Найдите чаты заново.").arg(name));
			}
			if (std::find(chosen.begin(), chosen.end(), history) != chosen.end()) {
				return u"duplicate chat"_q;
			}
			chosen.push_back(history);
			always.insert(history);
			never.erase(history);
			if (std::find(card.chats.begin(), card.chats.end(), history) == card.chats.end()) {
				card.chats.push_back(history);
			}
		}
		if (always.size() > limits.dialogFiltersChatsCurrent()) {
			return FolderProblem(card, FolderChatLimitReason(always.size(), limits.dialogFiltersChatsCurrent()),
				FolderChatLimitText(name, always.size(), limits.dialogFiltersChatsCurrent()));
		}
		auto target = Data::ChatFilter(id, original.title(),
			existing || args["emoji"].isNull() ? original.iconEmoji() : emoji,
			original.colorIndex(), original.flags(), std::move(always), original.pinned(), std::move(never));
		plans.append(QJsonObject{
			{ "id", id }, { "name", existing ? existing->titleText().text : name },
			{ "exists", existing != nullptr },
			{ "emoji", target.iconEmoji() }, { "chats", args["chats"].toArray() },
			{ "count", int(chosen.size()) }, { "total", int(target.always().size()) },
			{ "before", existing ? PackFolder(*existing) : QString() }, { "after", PackFolder(target) },
		});
	}
	auto existingCount = 0;
	for (const auto &filter : session->data().chatsFilters().list()) {
		existingCount += filter.id() != 0;
	}
	const auto remaining = std::max(0, limits.dialogFiltersCurrent() - existingCount);
	if (creating > remaining) {
		return FolderProblem(card, u"folder limit reached"_q,
			Text("There is no room for %1 of the new folders. You can create %2 more.",
				"Не хватает места для %1 новых папок. Можно создать ещё %2.")
				.arg(creating - remaining).arg(remaining));
	}
	card.snapshot = { { "folders", plans }, { "order", FolderOrder(session) } };
	card.title = Text("Set up folders", "Настроить папки");
	card.detail = Text("Create %1, add chats to %2 existing folders.",
		"Создам %1, дополню существующие — %2.").arg(creating).arg(plans.size() - creating);
	return {};
}

struct Arrangement final : std::enable_shared_from_this<Arrangement> {
	Main::Session *session = nullptr;
	QJsonArray plans;
	QJsonArray order;
	QJsonArray expectedOrder;
	QJsonArray completed;
	QStringList messages;
	ActionDone done;
	std::vector<History*> chats;
	int index = 0;
	bool undoing = false;

	QJsonObject undoRecord() const;
	void stop(QString reason, QString detail = {});
	void next();
};

QJsonObject Arrangement::undoRecord() const {
	auto entries = completed;
	if (undoing) {
		entries = {};
		for (auto i = index; i != plans.size(); ++i) {
			entries.append(plans[i]);
		}
	}
	return entries.isEmpty() ? QJsonObject() : QJsonObject{
		{ "folders", entries }, { "order", order }, { "expected_order", expectedOrder },
	};
}

void Arrangement::stop(QString reason, QString detail) {
	const auto name = index < plans.size() ? plans[index].toObject()["name"].toString() : QString();
	auto result = messages;
	if (!detail.isEmpty()) result.push_back(std::move(detail));
	result.push_back(Text("Could not finish “%1”. The remaining folders were left as they were.",
		"Не получилось закончить «%1». Остальные папки не изменены.").arg(name));
	done({ false, result.join('\n'), QString::number(index) + u" folders done; "_q + reason, undoRecord() });
}

void Arrangement::next() {
	if (index == plans.size()) {
		done({ true, messages.join('\n'), {}, undoing ? QJsonObject() : undoRecord() });
		return;
	}
	if (!ChatsAllowed(session, chats)) {
		stop(u"changed"_q);
		return;
	}
	const auto plan = plans[index].toObject();
	const auto id = plan["id"].toInt();
	const auto prior = plan[undoing ? "expected" : "before"].toString();
	const auto targetState = plan[undoing ? "before" : "after"].toString();
	const auto remove = targetState.isEmpty();
	if (FolderOrder(session) != expectedOrder || FolderState(session, id) != prior) {
		stop(u"changed"_q);
		return;
	}
	const auto current = FolderById(session, id);
	if (current && !FolderAllowed(*current, remove)) {
		stop(u"changed"_q);
		return;
	}
	auto target = Data::ChatFilter();
	if (!remove) {
		const auto saved = UnpackFolder(targetState);
		if (!saved) {
			stop(u"invalid folder snapshot"_q);
			return;
		}
		target = Data::ChatFilter::FromTL(*saved, &session->data());
		const auto maximum = Data::PremiumLimits(session).dialogFiltersChatsCurrent();
		if (target.always().size() > maximum) {
			stop(FolderChatLimitReason(target.always().size(), maximum),
				FolderChatLimitText(plan["name"].toString(), target.always().size(), maximum));
			return;
		}
		if (!FolderAllowed(target) || target.id() != id
			|| (!FolderById(session, id) && !CanAddFolder(session))) {
			stop(u"folder unavailable or limit reached"_q);
			return;
		}
	}
	const auto self = shared_from_this();
	session->api().request(MTPmessages_UpdateDialogFilter(
		MTP_flags(remove ? MTPmessages_UpdateDialogFilter::Flags()
			: MTPmessages_UpdateDialogFilter::Flag::f_filter),
		MTP_int(id), remove ? MTPDialogFilter() : target.tl()
	)).done([=](const MTPBool &result) {
		if (!mtpIsTrue(result)) {
			self->stop(u"folder update rejected"_q);
			return;
		}
		if (remove) {
			self->session->data().chatsFilters().remove(id);
		} else {
			self->session->data().chatsFilters().setFromServer(target);
		}
		self->expectedOrder = UpdatedOrder(self->expectedOrder, id, remove);
		self->completed.append(QJsonObject{
			{ "id", id }, { "name", plan["name"] }, { "before", prior }, { "expected", targetState },
		});
		self->messages.push_back(self->undoing
			? Text("Restored “%1”", "Возвращено «%1»").arg(plan["name"].toString())
			: Text("Done “%1”", "Готово «%1»").arg(plan["name"].toString()));
		++self->index;
		self->next();
	}).fail([self](const MTP::Error &) { self->stop(u"folder update rejected"_q); }).send();
}

void SubmitArrangement(Main::Session *session, ActionCard card, ActionDone done) {
	const auto undoing = !card.undo.isEmpty();
	const auto data = undoing ? card.undo : card.snapshot;
	const auto plans = data["folders"].toArray();
	const auto order = data[undoing ? "expected_order" : "order"].toArray();
	if (!session->data().chatsFilters().loaded() || plans.isEmpty() || plans.size() > 10
		|| order != FolderOrder(session)) {
		done({ false, {}, u"changed"_q });
		return;
	}
	auto creating = 0;
	auto ids = QSet<int>();
	for (const auto &value : plans) {
		const auto plan = value.toObject();
		const auto id = plan["id"].toInt();
		const auto targetState = plan[undoing ? "before" : "after"].toString();
		if (id <= 0 || ids.contains(id)
			|| FolderState(session, id) != plan[undoing ? "expected" : "before"].toString()) {
			done({ false, {}, u"changed"_q });
			return;
		}
		ids.insert(id);
		const auto current = FolderById(session, id);
		if (current && !FolderAllowed(*current, targetState.isEmpty())) {
			done({ false, {}, u"changed"_q });
			return;
		}
		if (!targetState.isEmpty()) {
			const auto saved = UnpackFolder(targetState);
			if (!saved) {
				done({ false, {}, u"invalid folder snapshot"_q });
				return;
			}
			const auto target = Data::ChatFilter::FromTL(*saved, &session->data());
			const auto maximum = Data::PremiumLimits(session).dialogFiltersChatsCurrent();
			if (target.always().size() > maximum) {
				done({ false, FolderChatLimitText(plan["name"].toString(), target.always().size(), maximum),
					FolderChatLimitReason(target.always().size(), maximum) });
				return;
			}
			if (target.id() != id || !FolderAllowed(target)) {
				done({ false, {}, u"folder unavailable or limit reached"_q });
				return;
			}
			creating += !FolderById(session, id);
		}
	}
	auto currentCount = 0;
	for (const auto &filter : session->data().chatsFilters().list()) currentCount += filter.id() != 0;
	if (creating && currentCount + creating > Data::PremiumLimits(session).dialogFiltersCurrent()) {
		done({ false, {}, u"folder limit reached"_q });
		return;
	}
	const auto job = std::make_shared<Arrangement>();
	job->session = session;
	job->chats = card.chats;
	job->plans = plans;
	job->order = data["order"].toArray();
	job->expectedOrder = order;
	job->undoing = undoing;
	job->done = std::move(done);
	job->next();
}

} // namespace

QString PrepareFolder(Main::Session *session, const ToolLabels &labels, ActionCard &card) {
	if (card.name == u"arrange_folders"_q) {
		return PrepareArrangement(session, labels, card);
	}
	const auto &args = card.args;
	const auto change = args["change"].toString();
	const auto create = change == u"create"_q;
	const auto rename = change == u"rename"_q;
	if (card.name != u"manage_folder"_q || args.size() != 3
		|| !args["change"].isString() || !args["folder"].isString()
		|| (!create && !rename && change != u"delete"_q)
		|| (rename ? !args["new_name"].isString() : !args["new_name"].isNull())) {
		return u"invalid arguments"_q;
	}
	const auto title = args["folder"].toString().trimmed();
	const auto newName = args["new_name"].toString().trimmed();
	if (rename && !ValidFolderName(newName, true)) {
		return FolderProblem(card, u"invalid folder name"_q,
			Text("Folder names must be from 1 to 12 characters.",
				"Имя папки должно быть от 1 до 12 знаков."));
	}
	auto &filters = session->data().chatsFilters();
	if (!filters.loaded()) {
		return u"folders unavailable"_q;
	}
	auto folder = static_cast<const Data::ChatFilter*>(nullptr);
	for (const auto &filter : filters.list()) {
		if (filter.id() && filter.titleText().text.compare(title, Qt::CaseInsensitive) == 0) {
			if (folder) {
				return u"ambiguous folder"_q;
			}
			folder = &filter;
		}
	}
	if (create && !folder && !ValidFolderName(title, true)) {
		return FolderProblem(card, u"invalid folder name"_q,
			Text("Folder names must be from 1 to 12 characters.",
				"Имя папки должно быть от 1 до 12 знаков."));
	}
	if (create && folder) {
		return u"folder exists"_q;
	} else if (!create && !folder) {
		return u"folder not found"_q;
	} else if (create && !CanAddFolder(session)) {
		return FolderProblem(card, u"folder limit reached"_q,
			Text("The folder limit for this account is %1. Remove an unused folder first.",
				"Достигнут предел папок в этом аккаунте — %1. Уберите ненужную папку.")
				.arg(Data::PremiumLimits(session).dialogFiltersCurrent()));
	}
	card.chats.clear();
	card.sources.clear();
	card.lines.clear();
	card.detail.clear();
	if (folder && !FolderAllowed(*folder, !rename)) {
		return rename ? u"folder unavailable"_q : u"changed"_q;
	}
	auto id = folder ? int(folder->id()) : 2;
	while (create && FolderById(session, id)) {
		++id;
	}
	card.args["folder"] = title;
	if (rename) {
		card.args["new_name"] = newName;
	}
	card.snapshot = {
		{ "id", id },
		{ "folder", folder ? PackFolder(*folder) : QString() },
		{ "order", FolderOrder(session) },
	};
	const auto shownName = folder ? folder->titleText().text : title;
	card.title = create
		? Text("Create folder “%1”", "Создать папку «%1»").arg(shownName)
		: rename ? Text("Rename folder “%1”", "Переименовать папку «%1»").arg(shownName)
		: Text("Delete folder “%1”", "Удалить папку «%1»").arg(shownName);
	card.detail = rename
		? Text("New name: %1", "Новое имя: %1").arg(newName)
		: create ? QString() : Text("Only the folder is deleted. Its chats stay.",
			"Удалится только папка. Чаты останутся.");
	return {};
}

void SubmitFolder(Main::Session *session, ActionCard card, ActionDone done) {
	if (!ChatsAllowed(session, card.chats)) {
		done({ false, {}, u"changed"_q });
		return;
	}
	if (card.name == u"arrange_folders"_q) {
		SubmitArrangement(session, std::move(card), std::move(done));
		return;
	}
	const auto undoing = !card.undo.isEmpty();
	if (!session->data().chatsFilters().loaded()) {
		done({ false, {}, u"folders unavailable"_q });
		return;
	}
	if (!undoing) {
		auto current = ActionCard();
		current.name = card.name;
		current.args = card.args;
		if (!PrepareFolder(session, ToolLabels(), current).isEmpty()
			|| current.snapshot != card.snapshot) {
			done({ false, {}, u"changed"_q });
			return;
		}
	}
	const auto state = undoing ? card.undo : card.snapshot;
	const auto id = state["id"].toInt();
	const auto expected = state[undoing ? "expected" : "folder"].toString();
	const auto expectedOrder = state[undoing ? "expected_order" : "order"].toArray();
	if (id <= 0 || FolderState(session, id) != expected || FolderOrder(session) != expectedOrder) {
		done({ false, {}, u"changed"_q });
		return;
	}
	const auto before = undoing ? state["before"].toString() : expected;
	const auto order = state["order"].toArray();
	auto target = Data::ChatFilter();
	const auto remove = undoing ? before.isEmpty() : card.args["change"] == u"delete"_q;
	const auto current = FolderById(session, id);
	if (current && !FolderAllowed(*current, remove)) {
		done({ false, {}, u"changed"_q });
		return;
	}
	if (undoing && !before.isEmpty()) {
		const auto saved = UnpackFolder(before);
		if (!saved) {
			done({ false, {}, u"invalid folder snapshot"_q });
			return;
		}
		target = Data::ChatFilter::FromTL(*saved, &session->data());
	} else if (!undoing && !remove) {
		if (current) {
			target = current->withoutSecretChats().withTitle({
				{ card.args["new_name"].toString() },
				current->staticTitle(),
			});
		} else {
			target = Data::ChatFilter(id, { { card.args["folder"].toString() }, false }, {}, {}, {}, {}, {}, {});
		}
	}
	if (!remove && (target.id() != id || !FolderAllowed(target)
		|| (!current && (!CanAddFolder(session)
			|| target.always().size() > Data::PremiumLimits(session).dialogFiltersChatsCurrent())))) {
		done({ false, {}, u"folder unavailable or limit reached"_q });
		return;
	}
	const auto after = remove ? QString() : PackFolder(target);
	const auto afterOrder = UpdatedOrder(expectedOrder, id, remove);
	const auto finish = [=] {
		done({ true, undoing ? Text("Restored", "Возвращено") : Text("Done", "Готово"), {},
			undoing ? QJsonObject() : QJsonObject{
				{ "id", id }, { "before", before }, { "expected", after },
				{ "order", order }, { "expected_order", afterOrder },
			} });
	};
	session->api().request(MTPmessages_UpdateDialogFilter(
		MTP_flags(remove ? MTPmessages_UpdateDialogFilter::Flags()
			: MTPmessages_UpdateDialogFilter::Flag::f_filter),
		MTP_int(id), remove ? MTPDialogFilter() : target.tl()
	)).done([=](const MTPBool &result) {
		if (!mtpIsTrue(result)) {
			done({ false, {}, u"folder update rejected"_q });
			return;
		}
		auto &filters = session->data().chatsFilters();
		if (remove) {
			filters.remove(id);
		} else {
			filters.setFromServer(target);
		}
		if (!undoing || FolderOrder(session) == order) {
			finish();
			return;
		}
		if (FolderOrder(session) != afterOrder || FolderState(session, id) != after) {
			done({ false, Text("Folder restored, but its position changed.",
				"Папка восстановлена, но её место изменилось."), u"changed"_q });
			return;
		}
		auto ids = QVector<MTPint>();
		for (const auto &value : order) {
			ids.push_back(MTP_int(value.toInt()));
		}
		session->api().request(MTPmessages_UpdateDialogFiltersOrder(MTP_vector<MTPint>(ids)))
			.done([=](const MTPBool &result) {
				if (!mtpIsTrue(result)) {
					done({ false, Text("Folder restored, but its position could not be restored.",
						"Папка восстановлена, но вернуть её место не получилось."), u"folder order rejected"_q });
					return;
				}
				session->data().chatsFilters().apply(MTP_updateDialogFilterOrder(MTP_vector<MTPint>(ids)));
				finish();
			}).fail([=](const MTP::Error &) {
				done({ false, Text("Folder restored, but its position could not be restored.",
					"Папка восстановлена, но вернуть её место не получилось."), u"folder order rejected"_q });
			}).send();
	}).fail([=](const MTP::Error &) {
		done({ false, {}, u"folder update rejected"_q });
	}).send();
}

} // namespace HqAi
