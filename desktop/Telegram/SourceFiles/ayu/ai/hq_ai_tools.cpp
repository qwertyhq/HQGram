#include "ayu/ai/hq_ai_tools.h"

#include "ayu/ai/hq_ai_background.h"
#include "ayu/ai/hq_ai_chat_list.h"
#include "ayu/ai/hq_ai_chat_list_logic.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_news.h"
#include "data/data_folder.h"
#include "data/data_channel.h"
#include "data/data_chat_filters.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "dialogs/dialogs_main_list.h"
#include "dialogs/dialogs_row.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_components.h"
#include "history/view/history_view_element.h"
#include "main/main_session.h"

#include <QtCore/QJsonDocument>

#include <algorithm>
#include <set>
#include <array>
#include <map>

namespace HqAi {
namespace {

constexpr auto kResultFrame = 100;
constexpr auto kOverviewFrame = 120;
constexpr auto kNewsOverviewText = 500;

qsizetype JsonSize(const QJsonObject &entry) {
	return QString::fromUtf8(
		QJsonDocument(entry).toJson(QJsonDocument::Compact)).size() + 1;
}

QString InvalidArguments() {
	return QString::fromLatin1("Invalid tool arguments.");
}

bool NullableString(const QJsonValue &value) {
	return value.isNull() || value.isString();
}

QDateTime LocalDate(const QJsonValue &value, bool withTime, bool end) {
	if (value.isNull()) {
		return {};
	}
	const auto text = value.toString();
	if (withTime) {
		const auto format = QString::fromLatin1("yyyy-MM-ddTHH:mm");
		const auto result = QDateTime::fromString(text, format);
		return result.toString(format) == text ? result : QDateTime();
	}
	const auto format = QString::fromLatin1("yyyy-MM-dd");
	const auto date = QDate::fromString(text, format);
	return date.toString(format) == text
		? (end ? date.addDays(1).startOfDay() : date.startOfDay())
		: QDateTime();
}

} // namespace

QString ToolText(QString text) {
	static const auto contacts = QRegularExpression(QString::fromLatin1(
		R"((?:[\w.%+-]+@[\w.-]+\.[A-Za-z]{2,}|(?<!\w)@[\w]+|(?<!\w)\+?\d(?:[ ()-]*\d){8,14}(?!\w)))"));
	return ToolMessageText(text.remove(contacts));
}

QString ToolMessageText(QString text) {
	static const auto hidden = QRegularExpression(QString::fromLatin1(
		R"((?!\n|\x{200D})[\p{Cf}\p{Cc}])"));
	return text.remove(hidden).trimmed();
}

QString ToolPreviewText(QString text) {
	text = ToolMessageText(std::move(text));
	if (text.size() > 200) {
		text.truncate(text[199].isHighSurrogate() ? 199 : 200);
	}
	return text;
}

ToolArguments ParseToolArguments(
		const QString &name,
		const QJsonObject &arguments) {
	auto result = ToolArguments();
	if (name == QString::fromLatin1("sort_chats")) {
		const auto keys = QStringList{ "looking_for", "kinds", "folder", "unread_only", "active_since", "look_inside" };
		result.error = InvalidArguments();
		if (arguments.size() != keys.size()) {
			return result;
		}
		for (const auto &key : keys) {
			if (!arguments.contains(key)) {
				return result;
			}
		}
		const auto lookingFor = arguments["looking_for"];
		if (!lookingFor.isString() || lookingFor.toString().trimmed().isEmpty()
			|| lookingFor.toString().size() > 300 || !arguments["look_inside"].isBool()) {
			return result;
		}
		auto filters = arguments;
		filters.remove("looking_for");
		filters.remove("look_inside");
		filters.insert("query", QJsonValue());
		filters.insert("limit", 200);
		filters.insert("skip", 0);
		result = ParseToolArguments(QString::fromLatin1("find_chats"), filters);
		result.lookingFor = lookingFor.toString().trimmed();
		result.lookInside = arguments["look_inside"].toBool();
		return result;
	}
	if (name == QString::fromLatin1("app_state")) {
		if (!arguments.isEmpty()) {
			result.error = InvalidArguments();
		}
		return result;
	}
	const auto find = (name == QString::fromLatin1("find_chats"));
	const auto news = (name == QString::fromLatin1("read_news"));
	const auto read = (name == QString::fromLatin1("read_messages"));
	const auto preview = (name == QString::fromLatin1("preview_chats"));
	const auto search = (name == QString::fromLatin1("search_messages"));
	const auto scheduled = (name == QString::fromLatin1("scheduled_messages"));
	const auto keys = find
		? QStringList{ "query", "kinds", "unread_only", "active_since", "limit" }
		: preview
		? QStringList{ "chats", "count" }
		: scheduled
		? QStringList{ "chat" }
		: news
		? QStringList{ "feed", "query", "from", "to", "before", "limit" }
		: read
		? QStringList{ "chat", "from", "to", "unread_only", "before", "limit" }
		: search
		? QStringList{ "query", "chat", "from", "to", "mine_only", "limit" }
		: QStringList();
	result.error = InvalidArguments();
	const auto extra = find ? int(arguments.contains("skip")) + int(arguments.contains("folder")) : 0;
	if (keys.isEmpty() || keys.size() + extra != arguments.size()) {
		return result;
	}
	for (const auto &key : keys) {
		if (!arguments.contains(key)) {
			return result;
		}
	}
	if (scheduled) {
		const auto chat = arguments.value("chat");
		if (chat.isString() && !chat.toString().isEmpty()) {
			result.chat = chat.toString();
			result.error.clear();
		}
		return result;
	}
	const auto limit = arguments.value(preview ? "count" : "limit");
	if (!limit.isDouble() || limit.toDouble() != limit.toInt()
		|| limit.toInt() < 1 || limit.toInt() > (preview ? 5 : (read || find || news) ? 200 : 50)) {
		return result;
	}
	result.limit = limit.toInt();
	if (preview) {
		const auto chats = arguments.value("chats");
		if (!chats.isArray() || chats.toArray().isEmpty() || chats.toArray().size() > 100) {
			return result;
		}
		static const auto label = QRegularExpression(QString::fromLatin1("^c[1-9][0-9]*$"));
		for (const auto &chat : chats.toArray()) {
			const auto value = chat.toString();
			if (!chat.isString() || !label.match(value).hasMatch() || result.chats.contains(value)) {
				return result;
			}
			result.chats.push_back(value);
		}
		result.error.clear();
		return result;
	}
	if (find || search || news) {
		const auto query = arguments.value("query");
		if (!(find || news ? NullableString(query) : query.isString())) {
			return result;
		}
		result.query = query.toString().trimmed();
		if (search && result.query.isEmpty()) {
			return result;
		}
	}
	if (read || search || news) {
		const auto chat = news ? QJsonValue() : arguments.value("chat");
		if (!(read ? chat.isString() : NullableString(chat))) {
			return result;
		}
		result.chat = chat.toString();
		if (chat.isString() && result.chat.isEmpty()) {
			return result;
		}
		for (const auto &key : { "from", "to" }) {
			const auto value = arguments.value(key);
			if (!NullableString(value)) {
				return result;
			}
			const auto date = LocalDate(value, read, key[0] == 't');
			if (!value.isNull() && !date.isValid()) {
				return result;
			}
			(key[0] == 'f' ? result.from : result.to) = date;
		}
		if (result.from.isValid() && result.to.isValid()
			&& result.from >= result.to) {
			return result;
		}
	}
	if (find) {
		const auto folder = arguments.value("folder");
		if (!folder.isUndefined() && !NullableString(folder)) {
			return result;
		}
		result.folder = folder.toString().trimmed();
		if (folder.isString() && result.folder.isEmpty()) {
			return result;
		}
		const auto skip = arguments.value("skip");
		if (!skip.isUndefined() && (!skip.isDouble() || skip.toDouble() != skip.toInt()
			|| skip.toInt() < 0)) {
			return result;
		}
		result.skip = skip.toInt();
		const auto kinds = arguments.value("kinds");
		if (!kinds.isNull() && !kinds.isArray()) {
			return result;
		}
		const auto allowed = QStringList{ "person", "group", "channel", "bot" };
		for (const auto &kind : kinds.toArray()) {
			if (!kind.isString() || !allowed.contains(kind.toString())) {
				return result;
			}
			result.kinds.push_back(kind.toString());
		}
		const auto since = arguments.value("active_since");
		if (!NullableString(since)) {
			return result;
		}
		result.from = LocalDate(since, false, false);
		if (!since.isNull() && !result.from.isValid()) {
			return result;
		}
	}
	if (read || news) {
		const auto before = arguments.value("before");
		if (!before.isNull() && (!before.isDouble()
			|| before.toDouble() != before.toInt() || before.toInt() < 1)) {
			return result;
		}
		result.before = before.toInt();
	}
	if (news) {
		result.feed = arguments["feed"].toString();
		if (result.feed == "added" || result.feed == "for_you") {
			result.error.clear();
		}
		return result;
	}
	const auto boolean = arguments.value(search ? "mine_only" : "unread_only");
	if (!boolean.isBool()) {
		return result;
	}
	result.mineOnly = search && boolean.toBool();
	result.unreadOnly = !search && boolean.toBool();
	result.error.clear();
	return result;
}

QString ToolLabels::chatLabel(History *history) {
	if (!history) {
		return {};
	}
	const auto found = std::find(chats.begin(), chats.end(), history);
	if (found != chats.end()) {
		return QString::fromLatin1("c") + QString::number(found - chats.begin() + 1);
	}
	chats.push_back(history);
	return QString::fromLatin1("c") + QString::number(chats.size());
}

History *ToolLabels::history(const QString &label) const {
	if (!label.startsWith(QChar('c'))) {
		return nullptr;
	}
	const auto number = label.mid(1).toInt();
	return number > 0 && number <= int(chats.size())
		&& label == QString::fromLatin1("c") + QString::number(number)
		? chats[number - 1]
		: nullptr;
}

int ToolLabels::messageNumber(History *history, std::int64_t id) {
	if (!history || id <= 0) {
		return 0;
	}
	const auto entry = std::make_pair(history, id);
	const auto found = std::find(messages.begin(), messages.end(), entry);
	if (found != messages.end()) {
		return int(found - messages.begin() + 1);
	}
	messages.push_back(entry);
	return int(messages.size());
}

std::int64_t ToolLabels::message(History *history, int number) const {
	return number > 0 && number <= int(messages.size())
		&& messages[number - 1].first == history
		? messages[number - 1].second
		: 0;
}

std::vector<int> ScheduledNumbers(const QJsonObject &arguments) {
	if (arguments.size() != 1 || !arguments["messages"].isArray()) {
		return {};
	}
	const auto values = arguments["messages"].toArray();
	if (values.isEmpty() || values.size() > 20) {
		return {};
	}
	auto result = std::vector<int>();
	for (const auto &value : values) {
		const auto number = value.toInt();
		if (!value.isDouble() || value.toDouble() != number || number < 1
			|| std::find(result.begin(), result.end(), number) != result.end()) {
			return {};
		}
		result.push_back(number);
	}
	return result;
}

int ToolLabels::scheduledNumber(History *history, std::int64_t id) {
	if (!history || id <= 0) {
		return 0;
	}
	const auto entry = std::make_pair(history, id);
	for (const auto &[number, message] : scheduled) {
		if (message == entry) {
			return number;
		}
	}
	messages.emplace_back(nullptr, 0);
	const auto number = int(messages.size());
	scheduled.emplace(number, entry);
	return number;
}

std::pair<History*, std::int64_t> ToolLabels::scheduledMessage(int number) const {
	const auto found = scheduled.find(number);
	return found == scheduled.end() ? std::pair<History*, std::int64_t>() : found->second;
}

class ToolReader::Impl final : public QObject {
public:
	Impl(Main::Session *session, bool russian);
	void execute(
		QString name,
		QJsonObject arguments,
		ToolLabels &labels,
		std::function<void(ToolResult)> done);
	void cancel();
	void setOverviewLimit(int limit) {
		_overviewLimit = std::max(limit, 1000);
	}

private:
	void find();
	void appState();
	void preview();
	void previewNext(int slot);
	void previewDone(int slot, MessageSelection selection);
	void previewsFinished();
	[[nodiscard]] bool matches(History *history) const;
	void found(std::vector<History*> chats);
	void messages(MessageSelection selection, bool scheduled = false);
	void finish(ToolResult result);

	Main::Session *_session = nullptr;
	bool _russian = false;
	MessageLoader _loader;
	ToolLabels *_labels = nullptr;
	int _overviewLimit = RequestCharacters(0, false, {}, 0) * 3 / 5;
	History *_history = nullptr;
	ToolArguments _arguments;
	std::function<void(ToolResult)> _done;
	std::function<void()> _cancelRead;
	std::shared_ptr<NewsCursor> _newsCursor;
	struct Preview {
		History *history = nullptr;
		MessageSelection selection;
		std::int64_t before = 0;
		bool cached = false;
		std::map<std::int64_t, QJsonObject> originals;
	};
	std::vector<Preview> _previews;
	std::array<std::unique_ptr<MessageLoader>, 4> _previewLoaders;
	std::array<int, 4> _previewActive = { -1, -1, -1, -1 };
	int _previewIndex = 0;
	int _previewFinished = 0;
	bool _previewScheduling = false;
	int _generation = 0;

};

ToolReader::Impl::Impl(Main::Session *session, bool russian)
: _session(session)
, _russian(russian)
, _loader(session) {
}

bool UnjoinedChannel(History *history) {
	const auto channel = history ? history->peer->asChannel() : nullptr;
	return channel && channel->isBroadcast() && !channel->amIn();
}

bool PublicNewsChannel(History *history) {
	const auto channel = history ? history->peer->asChannel() : nullptr;
	return channel && channel->isBroadcast() && !channel->isForbidden()
		&& !channel->username().isEmpty();
}

ToolResult NewsResult(Main::Session *session, ToolLabels &labels,
		MessageSelection selection, int maximum, const std::function<bool(History*)> &permit) {
	if (!selection.error.isEmpty() && !selection.unavailable) {
		return { selection.error };
	}
	auto result = ToolResult();
	auto posts = std::vector<QJsonObject>();
	auto size = qsizetype(kResultFrame);
	auto skipped = false;
	std::erase_if(selection.messages, [&](Message &message) {
		const auto history = message.channels.front();
		if (!Allowed(history) || !permit(history)
			|| !Allowed(session->data().message(history->peer, MsgId(message.id)))) {
			skipped = true;
			return true;
		}
		std::erase_if(message.channels, [&](History *channel) {
			const auto denied = !Allowed(channel) || !permit(channel);
			skipped |= denied;
			return denied;
		});
		return false;
	});
	const auto overview = selection.overview;
	size += overview ? kOverviewFrame : 0;
	const auto seen = int(selection.messages.size());
	auto channelsSeen = std::set<History*>();
	if (overview) {
		for (const auto &message : selection.messages) {
			channelsSeen.insert(message.channels.begin(), message.channels.end());
		}
		selection.messages = SpreadNews(std::move(selection.messages), kNewsOverviewLimit);
	}
	auto truncated = selection.droppedOlder || int(selection.messages.size()) < seen;
	for (auto &message : selection.messages) {
		const auto history = message.channels.front();
		const auto chats = labels.chats.size();
		const auto messages = labels.messages.size();
		auto channels = QJsonArray();
		for (const auto channel : message.channels) {
			channels.append(QJsonObject{
				{ "chat", labels.chatLabel(channel) },
				{ "title", ToolText(ChatTitle(channel, Ayu::UseRussian())) },
			});
		}
		const auto first = channels.first().toObject();
		auto text = ToolMessageText(message.text);
		const auto cut = overview && text.size() > kNewsOverviewText;
		if (cut) {
			text.truncate(kNewsOverviewText - (text[kNewsOverviewText - 1].isHighSurrogate() ? 1 : 0));
			text += QChar(0x2026);
		}
		auto entry = QJsonObject{
			{ "number", labels.messageNumber(history, message.id) },
			{ "chat", first["chat"] }, { "title", first["title"] },
			{ "time", message.time }, { "text", text },
			{ "channels", channels },
		};
		if (cut) {
			entry["cut"] = true;
		}
		size += JsonSize(entry);
		if (size > maximum) {
			labels.chats.resize(chats);
			labels.messages.resize(messages);
			truncated = true;
			break;
		}
		posts.push_back(entry);
		for (const auto channel : message.channels) {
			if (!ranges::contains(result.chats, channel)) {
				result.chats.push_back(channel);
			}
		}
		message.chat = first["chat"].toString().mid(1).toInt();
		result.selection.messages.push_back(std::move(message));
	}
	result.selection.droppedOlder = truncated;
	auto data = QJsonObject{
		{ "channels", int(result.chats.size()) },
		{ "complete", !truncated && !selection.unavailable && !skipped },
		{ "truncated", truncated && !overview },
		{ "status", selection.unavailable ? "unavailable" : posts.empty() ? "empty" : "ok" },
	};
	if (overview) {
		std::stable_sort(posts.begin(), posts.end(), [](const auto &a, const auto &b) {
			return a["time"].toString() > b["time"].toString();
		});
		data["overview"] = true;
		data["from"] = selection.since;
		data["posts_seen"] = seen;
		data["channels_seen"] = int(channelsSeen.size());
	}
	auto list = QJsonArray();
	for (auto &post : posts) {
		list.append(std::move(post));
	}
	data["posts"] = list;
	result.output = QString::fromUtf8(QJsonDocument(data).toJson(QJsonDocument::Compact));
	return result;
}

bool PublicChannel(History *history) {
	if (!Allowed(history)) {
		return false;
	}
	const auto channel = history->peer->asChannel();
	return channel && channel->isBroadcast() && channel->amIn() && !channel->username().isEmpty();
}

namespace {

std::vector<History*> AvailableChats(Main::Session *session, bool contacts) {
	auto result = std::vector<History*>();
	auto seen = std::set<History*>();
	const auto append = [&](History *history) {
		if (result.size() < kMaxChats && seen.insert(history).second && Allowed(history)) {
			result.push_back(history);
		}
	};
	for (const auto row : *session->data().chatsList()->indexed()) {
		append(row->key().history());
	}
	if (const auto archive = session->data().folderLoaded(Data::Folder::kId)) {
		for (const auto row : *archive->chatsList()->indexed()) {
			append(row->key().history());
		}
	}
	if (contacts) {
		session->data().enumerateUsers([&](not_null<UserData*> user) {
			if (result.size() < kMaxChats && user->isContact()) {
				append(session->data().history(user).get());
			}
		});
	}
	std::stable_sort(result.begin(), result.end(), [](const auto a, const auto b) {
		return a->chatListTimeId() > b->chatListTimeId();
	});
	return result;
}

} // namespace

std::vector<History*> FolderChats(Main::Session *session, int folderId) {
	auto result = AvailableChats(session, false);
	if (!folderId) {
		return result;
	}
	const auto &filters = session->data().chatsFilters().list();
	const auto filter = std::find_if(filters.begin(), filters.end(), [&](const auto &value) {
		return value.id() == folderId;
	});
	if (filter == filters.end()) {
		return {};
	}
	std::erase_if(result, [&](History *history) { return !filter->contains(history); });
	return result;
}

void ToolReader::Impl::cancel() {
	if (const auto cancel = std::exchange(_cancelRead, {})) {
		cancel();
	}
	++_generation;
	for (auto &loader : _previewLoaders) {
		if (loader) {
			loader->cancel();
		}
	}
	_previewActive.fill(-1);
	_previews.clear();
	_previewIndex = _previewFinished = 0;
	_loader.cancel();
	_done = {};
	_labels = nullptr;
}

void ToolReader::Impl::execute(
		QString name,
		QJsonObject arguments,
		ToolLabels &labels,
		std::function<void(ToolResult)> done) {
	cancel();
	_done = std::move(done);
	_labels = &labels;
	_history = nullptr;
	_arguments = ParseToolArguments(name, arguments);
	if (!_arguments.error.isEmpty()) {
		finish({ _arguments.error });
		return;
	}
	if (name == u"read_news"_q) {
		const auto before = _arguments.before;
		_arguments.overview = !before && _arguments.query.isEmpty();
		if (before) {
			if (before > int(labels.messages.size())) {
				finish({ InvalidArguments() });
				return;
			}
			const auto [channel, id] = labels.messages[before - 1];
			if (!Allowed(channel) || id <= 0) {
				finish({ InvalidArguments() });
				return;
			}
			_arguments.beforeChannel = channel;
			_arguments.beforePost = id;
		}
		const auto generation = _generation;
		_cancelRead = ReadNews(_session, _arguments, [=](MessageSelection selection) {
			if (generation == _generation) {
				_cancelRead = {};
				finish({ {}, std::move(selection) });
			}
		}, &_newsCursor);
		return;
	}
	if (name == u"app_state"_q) {
		appState();
		return;
	}
	if (name == u"preview_chats"_q) {
		preview();
		return;
	}
	if (name == u"find_chats"_q) {
		find();
		return;
	}
	if (!_arguments.chat.isEmpty()) {
		_history = labels.history(_arguments.chat);
		if (!_history || &_history->session() != _session || !Allowed(_history)) {
			finish({ u"Unknown or unavailable chat label."_q });
			return;
		}
	}
	if (name == u"scheduled_messages"_q) {
		const auto generation = _generation;
		_cancelRead = ReadScheduled(_session, _history, _russian, [=](MessageSelection selection) {
			if (generation == _generation) {
				_cancelRead = {};
				messages(std::move(selection), true);
			}
		});
		return;
	}
	if (name == u"read_messages"_q) {
		const auto before = _arguments.before
			? labels.message(_history, _arguments.before)
			: 0;
		if (_arguments.before && !before) {
			finish({ u"Unknown message number for this chat."_q });
			return;
		}
		_loader.read(_history, {
			_arguments.from,
			_arguments.to,
			before,
			_arguments.limit,
			_arguments.unreadOnly,
		}, _russian, [=](MessageSelection selection) {
			messages(std::move(selection));
		});
	} else {
		_loader.search(_history, {
			_arguments.query,
			_arguments.from,
			_arguments.to,
			_arguments.limit,
			_arguments.mineOnly,
		}, _russian, [=](MessageSelection selection) {
			messages(std::move(selection));
		});
	}
}

namespace {

struct CachedPreview {
	MessageSelection selection;
	std::int64_t before = 0;
	bool complete = false;
	std::map<std::int64_t, QJsonObject> originals;
};

QJsonObject PreviewStamp(HistoryItem *item) {
	const auto edit = item->Get<HistoryMessageEdited>();
	return {
		{ u"text"_q, item->originalText().text },
		{ u"date"_q, item->date() },
		{ u"edit"_q, edit ? edit->date : 0 },
	};
}

CachedPreview PreviewFromCache(History *history, int count, bool russian) {
	auto result = CachedPreview();
	if (!history->loadedAtBottom()) {
		return result;
	}
	auto items = std::vector<HistoryItem*>();
	for (const auto &block : history->blocks) {
		for (const auto &element : block->messages) {
			items.push_back(element->data());
		}
	}
	if (const auto last = history->lastServerMessage()) {
		if (std::find(items.begin(), items.end(), last) == items.end()) {
			items.push_back(last);
		}
	}
	std::sort(items.begin(), items.end(), [](const auto a, const auto b) {
		return a->id > b->id;
	});
	for (const auto item : items) {
		if (item->id.bare <= 0) {
			continue;
		}
		result.before = item->id.bare;
		if (!Allowed(item)) {
			continue;
		}
		const auto text = ToolPreviewText(item->originalText().text);
		if (text.isEmpty()) {
			return {};
		}
		result.originals.emplace(item->id.bare, PreviewStamp(item));
		const auto author = item->author();
		const auto mine = author->isSelf();
		result.selection.messages.insert(result.selection.messages.begin(), Message{
			item->id.bare,
			mine ? (russian ? u"Я"_q : u"Me"_q) : ToolText(author->name()),
			QDateTime::fromSecsSinceEpoch(item->date()).toLocalTime().toString(Qt::ISODate),
			text, 0, mine,
		});
		if (result.selection.messages.size() >= count) {
			result.complete = true;
			break;
		}
	}
	result.complete |= history->loadedAtTop();
	return result;
}

} // namespace

void ToolReader::Impl::preview() {
	for (const auto &label : _arguments.chats) {
		const auto history = _labels->history(label);
		if (!history || &history->session() != _session || !Allowed(history)) {
			finish({ u"Unknown or unavailable chat label."_q });
			return;
		}
		const auto cached = PreviewFromCache(history, _arguments.limit, _russian);
		_previews.push_back({ history, cached.selection, cached.before, cached.complete, cached.originals });
	}
	_previewScheduling = true;
	for (auto slot = 0; slot < int(_previewLoaders.size()); ++slot) {
		previewNext(slot);
	}
	_previewScheduling = false;
	previewsFinished();
}

void ToolReader::Impl::previewNext(int slot) {
	while (_previewIndex < int(_previews.size())) {
		const auto index = _previewIndex++;
		auto &preview = _previews[index];
		if (preview.cached) {
			++_previewFinished;
			continue;
		}
		_previewActive[slot] = index;
		if (!_previewLoaders[slot]) {
			_previewLoaders[slot] = std::make_unique<MessageLoader>(_session);
		}
		const auto generation = _generation;
		_previewLoaders[slot]->read(preview.history, {
			.before = preview.before,
			.limit = _arguments.limit - int(preview.selection.messages.size()),
			.waitForFlood = true,
		}, _russian, [=](MessageSelection selection) {
			if (generation == _generation) {
				previewDone(slot, std::move(selection));
			}
		});
		return;
	}
	_previewActive[slot] = -1;
	previewsFinished();
}

void ToolReader::Impl::previewDone(int slot, MessageSelection selection) {
	const auto index = _previewActive[slot];
	if (index < 0 || index >= int(_previews.size())) {
		return;
	}
	auto &preview = _previews[index];
	if (!selection.error.isEmpty() && selection.error != u"no_messages"_q) {
		preview.selection.error = u"unavailable"_q;
	}
	preview.selection.messages.insert(preview.selection.messages.begin(),
		std::make_move_iterator(selection.messages.begin()),
		std::make_move_iterator(selection.messages.end()));
	std::sort(preview.selection.messages.begin(), preview.selection.messages.end(),
		[](const auto &a, const auto &b) { return a.id < b.id; });
	preview.cached = true;
	++_previewFinished;
	previewNext(slot);
}

void ToolReader::Impl::previewsFinished() {
	if (_previewScheduling || _previewFinished != int(_previews.size())) {
		return;
	}
	const auto valid = [=](const Preview &preview, const Message &message) {
		const auto item = _session->data().message(preview.history->peer, MsgId(message.id));
		if (item && !Allowed(item)) return false;
		const auto original = preview.originals.find(message.id);
		return original == preview.originals.end() || (item && PreviewStamp(item) == original->second);
	};
	std::erase_if(_previews, [](const Preview &preview) { return !Allowed(preview.history); });
	for (auto &preview : _previews) {
		std::erase_if(preview.selection.messages, [&](const Message &message) {
			return !valid(preview, message);
		});
	}
	const auto generation = _generation;
	InBackground(this, [previews = _previews, labels = *_labels, maximum = _overviewLimit]() mutable {
		auto result = ToolResult();
		auto chats = QJsonArray();
		auto size = qsizetype(kResultFrame);
		for (auto &preview : previews) {
			const auto history = preview.history;
			auto entries = QJsonArray();
			auto group = QJsonObject{
				{ u"chat"_q, labels.chatLabel(history) },
				{ u"messages"_q, entries },
				{ u"error"_q, preview.selection.error },
			};
			size += JsonSize(group);
			if (size > maximum) {
				result.selection.droppedOlder = true;
				break;
			}
			for (auto &message : preview.selection.messages) {
				message.text = ToolPreviewText(std::move(message.text));
				message.author = ToolText(std::move(message.author));
				message.links = {};
				if (message.text.isEmpty()) {
					continue;
				}
				const auto previous = labels.messages.size();
				message.chat = int(std::find(labels.chats.begin(), labels.chats.end(), history)
					- labels.chats.begin() + 1);
				const auto number = labels.messageNumber(history, message.id);
				const auto entry = QJsonObject{
					{ u"number"_q, number },
					{ u"chat"_q, labels.chatLabel(history) },
					{ u"name"_q, message.author },
					{ u"time"_q, message.time },
					{ u"text"_q, message.text },
				};
				size += JsonSize(entry);
				if (size > maximum) {
					labels.messages.resize(previous);
					result.selection.droppedOlder = true;
					break;
				}
				entries.append(entry);
				result.selection.messages.push_back(std::move(message));
			}
			group[u"messages"_q] = entries;
			chats.append(group);
			result.chats.push_back(history);
			if (result.selection.droppedOlder) {
				break;
			}
		}
		result.selection.chats = labels.chats;
		result.output = QString::fromUtf8(QJsonDocument(QJsonObject{
			{ u"chats"_q, chats },
			{ u"truncated"_q, result.selection.droppedOlder },
		}).toJson(QJsonDocument::Compact));
		return std::pair(std::move(labels.messages), std::move(result));
	}, [=](auto prepared) {
		if (generation != _generation) return;
		for (const auto &preview : _previews) {
			if (!Allowed(preview.history) || !std::all_of(preview.selection.messages.begin(),
					preview.selection.messages.end(), [&](const Message &message) {
						return valid(preview, message);
					})) {
				finish({ u"Source no longer available."_q });
				return;
			}
		}
		_labels->messages = std::move(prepared.first);
		finish(std::move(prepared.second));
	});
}

void ToolReader::Impl::find() {
	found(AvailableChats(_session, true));
}

void ToolReader::Impl::appState() {
	const auto added = AddedNewsCount(_session);
	auto result = ToolResult();
	auto folders = QJsonArray();
	auto size = qsizetype(kResultFrame);
	for (const auto &filter : _session->data().chatsFilters().list()) {
		if (!filter.id()) {
			continue;
		}
		const auto chats = FolderChats(_session, filter.id());
		if (chats.empty()) {
			continue;
		}
		auto unread = qint64(0);
		for (const auto history : chats) {
			unread += std::max(0, history->unreadCount());
		}
		const auto entry = QJsonObject{
			{ u"name"_q, ToolText(filter.titleText().text) },
			{ u"chats"_q, int(chats.size()) },
			{ u"unread"_q, unread },
		};
		size += JsonSize(entry);
		if (size > _overviewLimit) {
			result.selection.droppedOlder = true;
			break;
		}
		folders.append(entry);
		for (const auto history : chats) {
			if (std::find(result.chats.begin(), result.chats.end(), history) == result.chats.end()) {
				result.chats.push_back(history);
			}
		}
	}
	result.output = QString::fromUtf8(QJsonDocument(QJsonObject{
		{ u"folders"_q, folders },
		{ u"news"_q, QJsonObject{
			{ u"available"_q, NewsAvailable(_session) },
			{ u"added_channels"_q, added < 0 ? QJsonValue() : QJsonValue(added) },
		} },
		{ u"digests"_q, QJsonArray() },
		{ u"settings"_q, QJsonObject() },
		{ u"complete"_q, added >= 0 && ChatListComplete(_session) && !result.selection.droppedOlder },
	}).toJson(QJsonDocument::Compact));
	finish(std::move(result));
}

namespace {

bool MatchesChat(Main::Session *session, const ToolArguments &arguments,
		History *history, bool russian) {
	if (!Allowed(history) || &history->session() != session) {
		return false;
	}
	if (!arguments.folder.isEmpty()) {
		const auto &filters = session->data().chatsFilters().list();
		const auto member = std::any_of(filters.begin(), filters.end(), [&](const auto &filter) {
			return filter.id() && filter.contains(history)
				&& ToolText(filter.titleText().text).compare(arguments.folder, Qt::CaseInsensitive) == 0;
		});
		if (!member) {
			return false;
		}
	}
	const auto user = history->peer->asUser();
	const auto kind = user
		? (user->isBot() ? u"bot"_q : u"person"_q)
		: history->peer->isBroadcast() ? u"channel"_q : u"group"_q;
	return (arguments.query.isEmpty()
			|| ChatTitle(history, russian).contains(arguments.query, Qt::CaseInsensitive))
		&& (arguments.kinds.isEmpty() || arguments.kinds.contains(kind))
		&& (!arguments.unreadOnly || history->unreadCount() > 0)
		&& (!arguments.from.isValid()
			|| history->chatListTimeId() >= arguments.from.toSecsSinceEpoch());
}

} // namespace

std::vector<History*> SortCandidates(
		Main::Session *session,
		const ToolArguments &arguments) {
	if (!arguments.error.isEmpty()) {
		return {};
	}
	auto result = AvailableChats(session, false);
	std::erase_if(result, [&](History *history) {
		return !MatchesChat(session, arguments, history, Ayu::UseRussian());
	});
	return result;
}

QJsonObject SortMetadata(Main::Session *session, History *history) {
	if (!Allowed(history) || &history->session() != session) {
		return {};
	}
	const auto peer = history->peer;
	const auto user = peer->asUser();
	const auto kind = user ? (user->isBot() ? u"bot"_q : u"person"_q)
		: peer->isBroadcast() ? u"channel"_q : u"group"_q;
	auto folders = QJsonArray();
	for (const auto &filter : session->data().chatsFilters().list()) {
		if (filter.id() && filter.contains(history)) {
			folders.append(ToolText(filter.titleText().text));
		}
	}
	return {
		{ u"title"_q, ToolText(ChatTitle(history, Ayu::UseRussian())) },
		{ u"kind"_q, kind },
		{ u"description"_q, user ? QString() : ToolPreviewText(ToolText(peer->about())) },
		{ u"folders"_q, folders },
		{ u"muted"_q, history->muted() },
		{ u"last"_q, history->chatListTimeId() ? QDateTime::fromSecsSinceEpoch(
			history->chatListTimeId()).toLocalTime().toString(Qt::ISODate) : QString() },
	};
}

bool ToolReader::Impl::matches(History *history) const {
	return MatchesChat(_session, _arguments, history, _russian);
}

void ToolReader::Impl::found(std::vector<History*> chats) {
	std::erase_if(chats, [&](History *history) { return !matches(history); });
	auto labels = ToolLabels{ _labels->chats };
	auto page = QJsonArray();
	const auto total = int(chats.size());
	const auto first = std::min(_arguments.skip, total);
	for (auto index = first; index < total && page.size() < _arguments.limit; ++index) {
		const auto history = chats[index];
		const auto title = ToolText(ChatTitle(history, _russian));
		const auto user = history->peer->asUser();
		const auto kind = user
			? (user->isBot() ? u"bot"_q : u"person"_q)
			: history->peer->isBroadcast() ? u"channel"_q : u"group"_q;
		const auto last = history->chatListMessage();
		auto folders = QJsonArray();
		for (const auto &filter : _session->data().chatsFilters().list()) {
			if (filter.id() && filter.contains(history)) {
				folders.append(ToolText(filter.titleText().text));
			}
		}
		page.append(QJsonObject{
			{ u"chat"_q, labels.chatLabel(history) },
			{ u"folders"_q, folders },
			{ u"archived"_q, history->folder() != nullptr },
			{ u"title"_q, title },
			{ u"kind"_q, kind },
			{ u"unread"_q, history->unreadCount() },
			{ u"muted"_q, history->muted() },
			{ u"last_message_time"_q, QDateTime::fromSecsSinceEpoch(
				history->chatListTimeId()).toLocalTime().toString(Qt::ISODate) },
			{ u"last_author"_q, last
				? (last->author()->isSelf() ? u"me"_q : u"other"_q)
				: QString() },
		});
	}
	chats = std::vector<History*>(chats.begin() + first, chats.begin() + first + page.size());
	const auto generation = _generation;
	const auto count = _labels->chats.size();
	InBackground(this, [page = std::move(page), maximum = _overviewLimit,
			first, total, complete = ChatListComplete(_session)] {
		auto entries = QJsonArray();
		auto size = qsizetype(kResultFrame);
		for (const auto &entry : page) {
			size += JsonSize(entry.toObject());
			if (size > maximum) break;
			entries.append(entry);
		}
		auto output = QString::fromUtf8(QJsonDocument(QJsonObject{
			{ "chats", entries },
			{ "total", total },
			{ "more", first + entries.size() < total },
			{ "complete", complete },
		}).toJson(QJsonDocument::Compact));
		return std::pair(std::move(output), entries.size());
	}, [=, chats = std::move(chats)](auto page) mutable {
		if (generation != _generation) return;
		chats.resize(page.second);
		if (count != _labels->chats.size() || !std::all_of(
				chats.begin(), chats.end(), [&](History *history) { return matches(history); })) {
			finish({ u"Chat selection changed."_q });
			return;
		}
		for (const auto history : chats) {
			if (!ranges::contains(_labels->chats, history)) _labels->chats.push_back(history);
		}
		finish({ std::move(page.first), {}, std::move(chats) });
	});
}

void ToolReader::Impl::messages(MessageSelection selection, bool scheduled) {
	if (!selection.error.isEmpty() && selection.error != u"no_messages"_q) {
		finish({ selection.error });
		return;
	}
	const auto current = _history;
	const auto allowed = [=](const Message &message, const auto &chats) {
		const auto history = message.chat ? chats[message.chat - 1] : current;
		if (!Allowed(history)) return false;
		const auto item = _session->data().message(history->peer, MsgId(message.id));
		if (scheduled) return ScheduledAllowed(item);
		return !(item && !Allowed(item));
	};
	std::erase_if(selection.messages, [&](const Message &message) {
		return !allowed(message, selection.chats);
	});
	const auto generation = _generation;
	const auto chatCount = _labels->chats.size();
	InBackground(this, [selection = std::move(selection), current, scheduled,
			labels = *_labels, maximum = _overviewLimit]() mutable {
		auto result = ToolResult();
		auto entries = QJsonArray();
		auto size = qsizetype(kResultFrame);
		result.selection.droppedOlder = selection.droppedOlder;
		auto numbers = std::map<std::int64_t, int>();
		if (current && !scheduled) {
			for (auto i = 0; i < int(labels.messages.size()); ++i) {
				const auto &[history, id] = labels.messages[i];
				if (history == current) numbers.emplace(id, i + 1);
			}
		}
		const auto messageNumber = [&](History *history, std::int64_t id) {
			if (!current) return labels.messageNumber(history, id);
			const auto [i, added] = numbers.emplace(id, int(labels.messages.size() + 1));
			if (added) labels.messages.emplace_back(history, id);
			return i->second;
		};
		for (auto i = selection.messages.rbegin(); i != selection.messages.rend(); ++i) {
			auto &message = *i;
			const auto history = message.chat ? selection.chats[message.chat - 1] : current;
			message.text = ToolMessageText(std::move(message.text));
			message.author = ToolText(std::move(message.author));
			if (message.text.isEmpty()) {
				continue;
			}
			const auto chats = labels.chats.size();
			const auto messages = labels.messages.size();
			const auto label = labels.chatLabel(history);
			message.chat = int(ranges::find(labels.chats, history) - labels.chats.begin() + 1);
			const auto number = scheduled
				? labels.scheduledNumber(history, message.id)
				: messageNumber(history, message.id);
			const auto entry = QJsonObject{
				{ u"number"_q, number },
				{ u"chat"_q, label },
				{ u"name"_q, message.author },
				{ u"time"_q, message.time },
				{ u"text"_q, message.text },
			};
			size += JsonSize(entry);
			if (size > maximum) {
				labels.chats.resize(chats);
				labels.messages.resize(messages);
				std::erase_if(labels.scheduled, [&](const auto &entry) {
					return entry.first > messages;
				});
				result.selection.droppedOlder = true;
				break;
			}
			entries.insert(0, entry);
			result.selection.messages.insert(
				result.selection.messages.begin(), std::move(message));
			if (!ranges::contains(result.chats, history)) {
				result.chats.push_back(history);
			}
		}
		result.selection.chats = labels.chats;
		auto output = QJsonObject{
			{ u"messages"_q, entries },
			{ u"truncated"_q, result.selection.droppedOlder },
		};
		if (scheduled) {
			output[u"scheduled"_q] = true;
		}
		result.output = QString::fromUtf8(QJsonDocument(output).toJson(QJsonDocument::Compact));
		return std::pair(std::move(labels), std::move(result));
	}, [=](auto prepared) {
		if (generation != _generation) return;
		auto &[labels, result] = prepared;
		if (chatCount != _labels->chats.size()) {
			if (labels.chats.size() != chatCount) {
				finish({ u"Chat selection changed."_q });
				return;
			}
			labels.chats = _labels->chats;
		}
		for (const auto &message : result.selection.messages) {
			if (!allowed(message, result.selection.chats)) {
				finish({ u"Source no longer available."_q });
				return;
			}
		}
		*_labels = std::move(labels);
		finish(std::move(result));
	});
}

void ToolReader::Impl::finish(ToolResult result) {
	if (const auto done = std::exchange(_done, {})) {
		done(std::move(result));
	}
}

ToolReader::ToolReader(Main::Session *session, bool russian)
: _impl(std::make_unique<Impl>(session, russian)) {
}

ToolReader::~ToolReader() {
	cancel();
}

void ToolReader::execute(
		QString name,
		QJsonObject arguments,
		ToolLabels &labels,
		std::function<void(ToolResult)> done) {
	_impl->execute(std::move(name), std::move(arguments), labels, std::move(done));
}

void ToolReader::setOverviewLimit(int limit) {
	_impl->setOverviewLimit(limit);
}

void ToolReader::cancel() {
	_impl->cancel();
}

} // namespace HqAi
