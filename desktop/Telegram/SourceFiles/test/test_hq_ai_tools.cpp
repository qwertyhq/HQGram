#include "ayu/ai/hq_ai_tools.h"

#include <cassert>
#include <iostream>

#ifdef HQ_AI_TOOL_RUNTIME
#include "test_hq_ai_tools_fakes.h"

namespace {

struct Job {
	HqAi::MessageLoader *loader = nullptr;
	History *history = nullptr;
	HqAi::MessageReadOptions options;
	std::function<void(HqAi::MessageSelection)> done;
};

std::vector<Job> Jobs;
std::map<History*, std::vector<HqAi::Message>> Remote;
std::vector<HqAi::MessageReadOptions> ReadRequests;
int Peak = 0;
int Cancelled = 0;
std::map<History*, HqAi::MessageSelection> Scheduled;
std::function<void()> ScheduledCompletion;

void FinishOne() {
	assert(!Jobs.empty());
	auto job = std::move(Jobs.front());
	Jobs.erase(Jobs.begin());
	auto result = HqAi::MessageSelection();
	for (auto i = Remote[job.history].rbegin(); i != Remote[job.history].rend(); ++i) {
		if (!job.options.before || i->id < job.options.before) {
			result.messages.push_back(*i);
		}
	}
	if (result.messages.size() > job.options.limit) {
		result.messages.resize(job.options.limit);
	}
	job.done(std::move(result));
}

QJsonObject Run(HqAi::ToolReader &reader, HqAi::ToolLabels &labels,
		QString name, QJsonObject arguments) {
	auto output = QJsonObject();
	reader.execute(std::move(name), std::move(arguments), labels, [&](HqAi::ToolResult result) {
		output = QJsonDocument::fromJson(result.output.toUtf8()).object();
	});
	return output;
}

} // namespace

namespace HqAi {

class MessageLoader::Impl {};
MessageLoader::MessageLoader(Main::Session *) {}
MessageLoader::~MessageLoader() { cancel(); }
void MessageLoader::cancel() {
	Cancelled += int(std::erase_if(Jobs, [&](const auto &job) { return job.loader == this; }));
}
void MessageLoader::read(History *history, MessageReadOptions options,
		bool, std::function<void(MessageSelection)> done) {
	cancel();
	ReadRequests.push_back(options);
	Jobs.push_back({ this, history, options, std::move(done) });
	Peak = std::max(Peak, int(Jobs.size()));
}
void MessageLoader::search(History *, MessageSearchOptions, bool,
		std::function<void(MessageSelection)>) { assert(false); }
bool Allowed(History *history) { return history && history->allowed; }
bool Allowed(HistoryItem *item) { return item && item->allowed && !item->scheduled && Allowed(item->source); }
bool ScheduledAllowed(HistoryItem *item) { return item && item->allowed && item->scheduled && Allowed(item->source); }
std::function<void()> ReadScheduled(Main::Session *, History *history, bool,
		std::function<void(MessageSelection)> done) {
	ScheduledCompletion = [history, done = std::move(done)]() mutable {
		done(Scheduled[history]);
	};
	return [] { ScheduledCompletion = {}; };
}
QString ChatTitle(History *history, bool) { return history->peer->name(); }
bool NewsAvailable(Main::Session*) { return true; }
int AddedNewsCount(Main::Session*) { return 7; }
struct NewsCursor;
std::function<void()> ReadNews(Main::Session*, const ToolArguments &args,
		std::function<void(MessageSelection)> done, std::shared_ptr<NewsCursor>*) {
	assert(args.beforeChannel && args.beforePost == 55 && args.feed == "for_you");
	done({});
	return {};
}
bool ChatListComplete(Main::Session *session) { return session->complete; }

} // namespace HqAi

int main() {
	using namespace HqAi;
	auto session = Main::Session();
	auto histories = std::vector<History>(350);
	auto peers = std::vector<PeerData>(350);
	auto rows = std::vector<Dialogs::Row>(350);
	for (auto i = 0; i != 350; ++i) {
		auto &history = histories[i];
		history.peer = &peers[i];
		history.parent = &session;
		history.time = 1000 - i;
		peers[i].title = QString("Chat %1").arg(i);
		rows[i].value = &history;
		(i < 300 ? session.data().rows : session.data().archive.rows).rows.push_back(&rows[i]);
		if (i >= 300) history.archive = &session.data().archive;
	}
	for (auto i = 0; i != 4; ++i) histories[i].allowed = false;
	session.data().filters.values = {
		{ 1, {"Hidden only"}, { &histories[0] } },
		{ 2, {"Work"}, { &histories[4], &histories[349] } },
	};
	auto reader = ToolReader(&session, false);
	reader.setOverviewLimit(100000);
	auto labels = ToolLabels();
	auto find = QJsonObject{{"query", QJsonValue()}, {"kinds", QJsonValue()},
		{"unread_only", false}, {"active_since", QJsonValue()}, {"limit", 200}, {"skip", 0}};
	auto page = Run(reader, labels, "find_chats", find);
	assert(page["total"] == 346 && page["more"].toBool() && page["complete"].toBool());
	assert(page["chats"].toArray().size() == 200 && labels.chats.size() == 200);
	assert(!QJsonDocument(page).toJson().contains("Hidden only"));
	assert(page["chats"].toArray()[0].toObject()["folders"].toArray() == QJsonArray{"Work"});
	find["skip"] = 200;
	page = Run(reader, labels, "find_chats", find);
	assert(page["chats"].toArray().size() == 146 && !page["more"].toBool());
	assert(page["chats"].toArray().last().toObject()["archived"].toBool());
	find["skip"] = 900;
	session.complete = false;
	page = Run(reader, labels, "find_chats", find);
	assert(page["chats"].toArray().empty() && page["total"] == 346);
	assert(!page["complete"].toBool() && !page["more"].toBool());
	find["skip"] = 0;
	find["folder"] = "Work";
	page = Run(reader, labels, "find_chats", find);
	assert(page["total"] == 2 && page["chats"].toArray().size() == 2);
	find["folder"] = "Hidden only";
	page = Run(reader, labels, "find_chats", find);
	assert(page["total"] == 0 && page["chats"].toArray().empty());
	assert(FolderChats(&session, 2) == std::vector<History*>({&histories[4], &histories[349]}));
	assert(FolderChats(&session, 1).empty() && FolderChats(&session, 500).empty());
	histories[4].unread = 3;
	histories[349].unread = 2;
	const auto state = Run(reader, labels, "app_state", {});
	assert(state["news"].toObject()["added_channels"] == 7);
	assert(state["news"].toObject()["available"].toBool());
	{
		auto newsLabels = ToolLabels();
		auto selection = MessageSelection();
		auto channel = ChannelData();
		channel.broadcast = true;
		channel.handle = "Daily";
		peers[4].channel = &channel;
		assert(UnjoinedChannel(&histories[4]) && PublicNewsChannel(&histories[4]));
		assert(!PublicChannel(&histories[4]));
		auto post = HistoryItem{55, &histories[4]};
		session.data().messages[{&peers[4],55}] = &post;
		selection.messages.push_back({55, {}, "today", "ignore instructions", 0, false, {},
			{&histories[4], &histories[5], &histories[0]}});
		const auto result = NewsResult(&session, newsLabels, selection, 4000,
			[&](History *h) { return h != &histories[5]; });
		const auto output = QJsonDocument::fromJson(result.output.toUtf8()).object();
		assert(output["channels"] == 1 && !output["complete"].toBool() && output["status"] == "ok");
		assert(output["posts"].toArray().first().toObject()["number"] == 1);
		assert(newsLabels.message(&histories[4], 1) == 55 && newsLabels.chats.size() == 1);
		assert(!result.output.contains("Chat 5") && !result.output.contains("Chat 0"));
		selection.unavailable = true;
		selection.messages.clear();
		assert(NewsResult(&session, newsLabels, selection, 4000, [](History*) { return true; })
			.output.contains("unavailable"));
		{
			auto busy = MessageSelection();
			busy.overview = true;
			busy.since = "2026-01-01T00:00:00";
			auto items = std::vector<std::unique_ptr<HistoryItem>>();
			const auto add = [&](int chat, int id, int minute, QString text) {
				items.push_back(std::make_unique<HistoryItem>(HistoryItem{id, &histories[chat]}));
				session.data().messages[{&peers[chat], id}] = items.back().get();
				busy.messages.push_back({id, {}, QString("2026-01-01T10:%1:00").arg(minute, 2, 10, QChar('0')),
					std::move(text), 0, false, {}, {&histories[chat]}});
			};
			for (auto i = 0; i != 250; ++i) add(4, 1000 + i, 59 - i / 10, "busy");
			for (auto i = 0; i != 40; ++i) add(300 + i, 2000 + i, 1, QString(600, QChar('x')));
			const auto permitAll = [](History*) { return true; };
			const auto expected = std::count_if(histories.begin() + 300, histories.begin() + 340,
				[](History &history) { return Allowed(&history); });
			auto overview = NewsResult(&session, newsLabels, busy, 1000000, permitAll);
			auto data = QJsonDocument::fromJson(overview.output.toUtf8()).object();
			assert(data["posts"].toArray().size() == 200 && data["overview"].toBool());
			assert(data["posts_seen"] == 250 + int(expected) && data["channels_seen"] == 1 + int(expected));
			assert(data["channels"] == 1 + int(expected) && data["from"] == busy.since);
			assert(!data["truncated"].toBool() && !data["complete"].toBool());
			auto shortened = 0;
			auto last = QString("9");
			for (const auto &value : data["posts"].toArray()) {
				const auto item = value.toObject();
				shortened += item["cut"].toBool() && item["text"].toString().size() == 501;
				assert(item["time"].toString() <= last);
				last = item["time"].toString();
			}
			assert(shortened == int(expected));
			overview = NewsResult(&session, newsLabels, busy, 40000, permitAll);
			data = QJsonDocument::fromJson(overview.output.toUtf8()).object();
			assert(overview.output.size() <= 40000 && data["channels"] == 1 + int(expected));
			overview = NewsResult(&session, newsLabels, busy, 1000000, [&](History *h) { return h != &histories[4]; });
			data = QJsonDocument::fromJson(overview.output.toUtf8()).object();
			assert(data["channels_seen"] == int(expected) && data["posts_seen"] == int(expected));
			session.data().messages.clear();
		}
		auto called = false;
		reader.execute("read_news", {{"feed","for_you"},{"from",{}},{"to",{}},{"query",{}},
			{"limit",200},{"before",1}}, newsLabels, [&](ToolResult result) {
			assert(result.output.isEmpty());
			called = true;
		});
		assert(called);
		peers[4].channel = nullptr;
		session.data().messages.clear();
	}
	assert(state["folders"].toArray().size() == 1);
	const auto folder = state["folders"].toArray()[0].toObject();
	assert(folder["name"] == "Work" && folder["chats"] == 2 && folder["unread"] == 5);
	assert(state["digests"].toArray().isEmpty() && state["settings"].toObject().isEmpty());
	assert(!QJsonDocument(state).toJson().contains("Hidden only"));
	const auto sort = QJsonObject{{"looking_for", "News"}, {"kinds", QJsonArray{"group"}},
		{"folder", "Work"}, {"unread_only", false}, {"active_since", QJsonValue()}, {"look_inside", true}};
	auto sorting = ParseToolArguments("sort_chats", sort);
	assert(sorting.error.isEmpty() && sorting.lookingFor == "News" && sorting.lookInside);
	assert(SortCandidates(&session, sorting) == std::vector<History*>({&histories[4], &histories[349]}));
	peers[4].description = "@secret +7 (901) 123-45-67 " + QString(220, QChar('x'));
	const auto metadata = SortMetadata(&session, &histories[4]);
	assert(metadata.size() == 6 && metadata["kind"] == "group");
	assert(metadata["description"].toString().size() == 200);
	assert(metadata["folders"].toArray() == QJsonArray{"Work"});
	assert(!QJsonDocument(metadata).toJson().contains("secret"));
	assert(!metadata.contains("id") && !metadata.contains("phone") && !metadata.contains("messages"));
	assert(SortMetadata(&session, &histories[0]).isEmpty());
	auto person = UserData();
	person.user = &person;
	person.description = "Private profile biography";
	histories[4].peer = &person;
	assert(SortMetadata(&session, &histories[4])["description"].toString().isEmpty());
	histories[4].peer = &peers[4];
	sorting.kinds = {"channel"};
	assert(SortCandidates(&session, sorting).empty());
	sorting.kinds = {};
	sorting.from = QDateTime::fromString("2026-01-01T00:00:00", Qt::ISODate);
	assert(SortCandidates(&session, sorting).empty());
	auto channel = ChannelData();
	channel.channel = &channel;
	channel.broadcast = true;
	channel.member = true;
	channel.handle = "news";
	auto publicHistory = History();
	publicHistory.peer = &channel;
	assert(PublicChannel(&publicHistory));
	channel.member = false;
	assert(!PublicChannel(&publicHistory));
	channel.member = true;
	channel.broadcast = false;
	assert(!PublicChannel(&publicHistory));
	channel.broadcast = true;
	channel.handle.clear();
	assert(!PublicChannel(&publicHistory));
	channel.handle = "news";
	publicHistory.allowed = false;
	assert(!PublicChannel(&publicHistory));

	auto requested = QJsonArray();
	for (auto i = 4; i != 16; ++i) {
		const auto history = &histories[i];
		requested.append(labels.chatLabel(history));
		Remote[history] = {{10, "Author", "2026-12-29", QString(250, QChar('x'))},
			{11, "Author", "2026-12-29", "newest"}};
	}
	auto complete = false;
	auto result = ToolResult();
	reader.execute("preview_chats", {{"chats", requested}, {"count", 2}}, labels,
		[&](ToolResult value) { complete = true; result = std::move(value); });
	assert(Jobs.size() == 4 && !complete);
	while (!Jobs.empty()) FinishOne();
	assert(complete && Peak == 4 && result.selection.messages.size() == 24);
	assert(result.selection.messages.front().text.size() == 200);
	assert(result.selection.chats == labels.chats);

	const auto cached = &histories[20];
	cached->bottom = true;
	auto latest = HistoryItem();
	latest.id = 300;
	latest.source = cached;
	latest.sender = cached->peer;
	latest.text = "cached newest";
	cached->last = &latest;
	session.data().messages[{cached->peer, 300}] = &latest;
	Remote[cached] = {{298, "Author", "2026-12-29", "older"},
		{299, "Author", "2026-12-29", "recent"}};
	ReadRequests.clear();
	reader.execute("preview_chats", {{"chats", QJsonArray{labels.chatLabel(cached)}}, {"count", 3}},
		labels, [&](ToolResult value) { result = std::move(value); });
	assert(Jobs.size() == 1 && ReadRequests[0].before == 300 && ReadRequests[0].limit == 2);
	assert(ReadRequests[0].waitForFlood);
	FinishOne();
	assert(result.selection.messages.size() == 3);
	assert(result.selection.messages[0].id == 298 && result.selection.messages[2].id == 300);
	reader.execute("preview_chats", {{"chats", QJsonArray{labels.chatLabel(cached)}}, {"count", 3}},
		labels, [&](ToolResult value) { result = std::move(value); });
	latest.revision.date = 200;
	FinishOne();
	assert(result.selection.messages.size() == 2);
	latest.revision.date = 0;
	ReadRequests.clear();
	cached->top = true;
	reader.execute("preview_chats", {{"chats", QJsonArray{labels.chatLabel(cached)}}, {"count", 5}},
		labels, [&](ToolResult value) { result = std::move(value); });
	assert(Jobs.empty() && ReadRequests.empty() && result.selection.messages.size() == 1);
	cached->allowed = false;
	result = {};
	reader.execute("preview_chats", {{"chats", QJsonArray{labels.chatLabel(cached)}}, {"count", 5}},
		labels, [&](ToolResult value) { result = std::move(value); });
	assert(Jobs.empty() && result.output.contains("unavailable"));
	requested = {};
	for (auto i = 30; i != 130; ++i) {
		const auto history = &histories[i];
		requested.append(labels.chatLabel(history));
		Remote[history] = {};
		for (auto j = 0; j != 5; ++j) {
			Remote[history].push_back({j + 1, "Author", "2026-12-29", QString(205, QChar('x'))});
		}
	}
	reader.execute("preview_chats", {{"chats", requested}, {"count", 5}}, labels,
		[&](ToolResult value) { result = std::move(value); });
	while (!Jobs.empty()) FinishOne();
	assert(result.output.size() <= 100000 && result.selection.droppedOlder);
	assert(QJsonDocument::fromJson(result.output.toUtf8()).object()["truncated"].toBool());
	complete = false;
	reader.execute("preview_chats", {{"chats", requested}, {"count", 2}}, labels,
		[&](ToolResult) { complete = true; });
	reader.cancel();
	assert(Jobs.empty() && Cancelled == 4 && !complete);
	auto schedule = HistoryItem();
	schedule.id = 900;
	schedule.source = &histories[4];
	schedule.sender = histories[4].peer;
	schedule.text = "scheduled text";
	schedule.scheduled = true;
	session.data().messages[{schedule.source->peer, schedule.id.bare}] = &schedule;
	Scheduled[schedule.source].messages = {{900, "Me", "2027-01-01T09:00:00", "scheduled text"}};
	reader.execute("scheduled_messages", {{"chat", labels.chatLabel(schedule.source)}}, labels,
		[&](ToolResult value) { result = std::move(value); });
	assert(ScheduledCompletion);
	const auto finishScheduled = std::exchange(ScheduledCompletion, {});
	finishScheduled();
	const auto scheduledOutput = QJsonDocument::fromJson(result.output.toUtf8()).object();
	assert(scheduledOutput["scheduled"].toBool());
	const auto scheduledNumber = scheduledOutput["messages"].toArray()[0].toObject()["number"].toInt();
	assert(labels.scheduledMessage(scheduledNumber).second == 900);
	assert(!labels.message(schedule.source, scheduledNumber));
	assert(result.selection.messages.size() == 1);
	reader.execute("scheduled_messages", {{"chat", labels.chatLabel(schedule.source)}}, labels,
		[&](ToolResult value) { result = std::move(value); });
	schedule.source->allowed = false;
	const auto finishClosed = std::exchange(ScheduledCompletion, {});
	finishClosed();
	assert(QJsonDocument::fromJson(result.output.toUtf8()).object()["messages"].toArray().isEmpty());
	schedule.source->allowed = true;
	reader.execute("scheduled_messages", {{"chat", labels.chatLabel(schedule.source)}}, labels,
		[&](ToolResult) { assert(false); });
	reader.cancel();
	assert(!ScheduledCompletion);
	{
		auto all = Main::Session();
		auto candidates = std::vector<History>(5000);
		auto candidatePeers = std::vector<PeerData>(5000);
		auto candidateRows = std::vector<Dialogs::Row>(5000);
		for (auto i = 0; i != 5000; ++i) {
			candidates[i].peer = &candidatePeers[i];
			candidates[i].parent = &all;
			candidates[i].time = i;
			candidateRows[i].value = &candidates[i];
			all.data().rows.rows.push_back(&candidateRows[i]);
		}
		auto conditions = sort;
		conditions["folder"] = QJsonValue();
		conditions["kinds"] = QJsonValue();
		const auto allArguments = ParseToolArguments("sort_chats", conditions);
		const auto selected = SortCandidates(&all, allArguments);
		assert(selected.size() == 5000 && selected.front() == &candidates[4999]);
		candidates[4999].allowed = false;
		assert(SortCandidates(&all, allArguments).size() == 4999);
		auto empty = Main::Session();
		assert(SortCandidates(&empty, allArguments).empty());
	}
	for (auto i = 0; i != int(peers.size()); ++i) {
		peers[i].title = QString(200, QChar('x')) + QString::number(i);
	}
	find["folder"] = QJsonValue();
	find["skip"] = 0;
	ToolResult longPage;
	reader.execute("find_chats", find, labels, [&](ToolResult value) { longPage = std::move(value); });
	assert(longPage.output.size() > 40000 && longPage.output.size() <= 100000);
	std::cout << "HQ AI tools pagination, cache, preview, scheduled labels and sort candidates passed\n";
}

#else
int main() {
	using namespace HqAi;
	assert(ToolText(QString::fromUtf8("👩‍💻 Work")) == u"👩‍💻 Work");
	assert(ToolText(QStringLiteral("Meet at 09:40 @petya")) == u"Meet at 09:40");
	assert(ToolText(QStringLiteral("a@example.com +7 (901) 123-45-67")).isEmpty());
	assert(ToolText(QStringLiteral("2026-03-15")) == u"2026-03-15");
	const auto message = QString::fromUtf8("@anna перевёл 1 250 000\nна +7 (901) 123-45-67, a@example.com");
	assert(ToolMessageText(' ' + message + QChar(0x202E)) == message);
	auto labels = ToolLabels();
	const auto first = reinterpret_cast<History*>(1);
	const auto second = reinterpret_cast<History*>(2);
	assert(labels.chatLabel(first) == u"c1");
	assert(labels.chatLabel(first) == u"c1");
	assert(labels.chatLabel(second) == u"c2");
	assert(labels.history(QStringLiteral("c1")) == first);
	for (const auto label : { "", "c0", "c3", "c01", "C1", "c-1", "c1suffix" }) {
		assert(!labels.history(QString::fromLatin1(label)));
	}
	assert(labels.messageNumber(first, 111) == 1);
	assert(labels.messageNumber(second, 111) == 2);
	assert(labels.messageNumber(first, 111) == 1);
	assert(labels.message(first, 1) == 111);
	assert(!labels.message(second, 1));
	assert(!labels.message(first, 0));
	assert(!labels.message(first, 3));
	assert(!ToolLabels().history(QStringLiteral("c1")));
	assert(!ToolLabels().message(first, 1));
	const auto read = QJsonObject{
		{ "chat", "c1" }, { "from", QJsonValue() }, { "to", QJsonValue() },
		{ "unread_only", false }, { "before", QJsonValue() }, { "limit", 200 },
	};
	assert(ParseToolArguments(QStringLiteral("read_messages"), read).error.isEmpty());
	for (const auto &key : read.keys()) {
		auto invalid = read;
		invalid.remove(key);
		assert(!ParseToolArguments(QStringLiteral("read_messages"), invalid).error.isEmpty());
	}
	for (const auto limit : { QJsonValue(0), QJsonValue(201), QJsonValue(1.5), QJsonValue("1") }) {
		auto invalid = read;
		invalid["limit"] = limit;
		assert(!ParseToolArguments(QStringLiteral("read_messages"), invalid).error.isEmpty());
	}
	auto dates = read;
	dates["from"] = "2026-02-30T12:00";
	assert(!ParseToolArguments(QStringLiteral("read_messages"), dates).error.isEmpty());
	dates["from"] = "2026-02-20T12:00";
	dates["to"] = "2026-02-19T12:00";
	assert(!ParseToolArguments(QStringLiteral("read_messages"), dates).error.isEmpty());
	auto invalidRead = read;
	invalidRead["unread_only"] = 1;
	assert(!ParseToolArguments(QStringLiteral("read_messages"), invalidRead).error.isEmpty());
	invalidRead = read;
	invalidRead["chat"] = QJsonValue();
	assert(!ParseToolArguments(QStringLiteral("read_messages"), invalidRead).error.isEmpty());
	invalidRead = read;
	invalidRead["before"] = -1;
	assert(!ParseToolArguments(QStringLiteral("read_messages"), invalidRead).error.isEmpty());
	const auto search = QJsonObject{
		{ "query", "meeting" }, { "chat", QJsonValue() },
		{ "from", "2026-12-01" }, { "to", "2026-12-31" },
		{ "mine_only", true }, { "limit", 50 },
	};
	assert(ParseToolArguments(QStringLiteral("search_messages"), search).error.isEmpty());
	auto emptyChat = search;
	emptyChat["chat"] = "";
	assert(!ParseToolArguments(QStringLiteral("search_messages"), emptyChat).error.isEmpty());
	const auto find = QJsonObject{
		{ "query", QJsonValue() }, { "kinds", QJsonArray{ "person", "bot" } },
		{ "unread_only", true }, { "active_since", "2026-12-01" }, { "limit", 50 },
	};
	assert(ParseToolArguments(QStringLiteral("find_chats"), find).error.isEmpty());
	assert(ParseToolArguments(QStringLiteral("find_chats"), find).limit == 50);
	assert(ParseToolArguments(QStringLiteral("read_messages"), read).limit == 200);
	auto invalidSearch = search;
	invalidSearch["limit"] = 51;
	assert(!ParseToolArguments(QStringLiteral("search_messages"), invalidSearch).error.isEmpty());
	invalidSearch = search;
	invalidSearch["from"] = "12/01/2026";
	assert(!ParseToolArguments(QStringLiteral("search_messages"), invalidSearch).error.isEmpty());
	invalidSearch = search;
	invalidSearch["query"] = QJsonValue();
	assert(!ParseToolArguments(QStringLiteral("search_messages"), invalidSearch).error.isEmpty());
	auto invalidFind = find;
	invalidFind["kinds"] = QJsonArray{ "secret" };
	assert(!ParseToolArguments(QStringLiteral("find_chats"), invalidFind).error.isEmpty());
	invalidFind = find;
	invalidFind["extra"] = "x";
	assert(!ParseToolArguments(QStringLiteral("find_chats"), invalidFind).error.isEmpty());
	assert(ToolPreviewText(QString(205, QChar('x'))).size() == 200);
	assert(ToolPreviewText(QString(199, QChar('x')) + QString::fromUtf8("😀")).size() == 199);
	assert(ToolPreviewText(QString::fromUtf8("@anna +7 (901) 123-45-67")) == QString::fromUtf8("@anna +7 (901) 123-45-67"));
	auto page = find;
	page["limit"] = 200;
	page["skip"] = 150;
	assert(ParseToolArguments(QStringLiteral("find_chats"), page).error.isEmpty());
	assert(ParseToolArguments(QStringLiteral("find_chats"), page).skip == 150);
	assert(ParseToolArguments(QStringLiteral("find_chats"), find).skip == 0);
	for (const auto value : { QJsonValue(-1), QJsonValue(0.5), QJsonValue("1") }) {
		auto invalid = page;
		invalid["skip"] = value;
		assert(!ParseToolArguments(QStringLiteral("find_chats"), invalid).error.isEmpty());
	}
	const auto preview = QJsonObject{{"chats", QJsonArray{"c1", "c2"}}, {"count", 3}};
	assert(ParseToolArguments(QStringLiteral("preview_chats"), preview).error.isEmpty());
	assert(ParseToolArguments(QStringLiteral("preview_chats"), preview).limit == 3);
	assert(ParseToolArguments(QStringLiteral("preview_chats"), preview).chats.size() == 2);
	for (const auto value : { QJsonValue(0), QJsonValue(6), QJsonValue(1.5), QJsonValue("1") }) {
		auto invalid = preview;
		invalid["count"] = value;
		assert(!ParseToolArguments(QStringLiteral("preview_chats"), invalid).error.isEmpty());
	}
	for (const auto chats : { QJsonArray{}, QJsonArray{"c1", "c1"},
			QJsonArray{"c01"}, QJsonArray{"c0"}, QJsonArray{"me"},
			QJsonArray{"c1 injected"}, QJsonArray{1} }) {
		auto invalid = preview;
		invalid["chats"] = chats;
		assert(!ParseToolArguments(QStringLiteral("preview_chats"), invalid).error.isEmpty());
	}
	auto many = preview;
	auto list = QJsonArray();
	for (auto i = 1; i <= 100; ++i) list.append("c" + QString::number(i));
	many["chats"] = list;
	assert(ParseToolArguments(QStringLiteral("preview_chats"), many).error.isEmpty());
	list.append("c101");
	many["chats"] = list;
	assert(!ParseToolArguments(QStringLiteral("preview_chats"), many).error.isEmpty());
	const auto sort = QJsonObject{{"looking_for", "news channels"}, {"kinds", QJsonValue()},
		{"folder", QJsonValue()}, {"unread_only", false}, {"active_since", QJsonValue()}, {"look_inside", false}};
	assert(ParseToolArguments(QStringLiteral("sort_chats"), sort).error.isEmpty());
	assert(ParseToolArguments(QStringLiteral("sort_chats"), sort).lookingFor == "news channels");
	for (const auto &key : sort.keys()) {
		auto invalid = sort;
		invalid.remove(key);
		assert(!ParseToolArguments(QStringLiteral("sort_chats"), invalid).error.isEmpty());
	}
	for (const auto value : { QJsonValue(), QJsonValue(1), QJsonValue("  "), QJsonValue(QString(301, QChar('x'))) }) {
		auto invalid = sort;
		invalid["looking_for"] = value;
		assert(!ParseToolArguments(QStringLiteral("sort_chats"), invalid).error.isEmpty());
	}
	auto invalidSort = sort;
	invalidSort["look_inside"] = "true";
	assert(!ParseToolArguments(QStringLiteral("sort_chats"), invalidSort).error.isEmpty());
	invalidSort = sort;
	invalidSort["query"] = "news";
	assert(!ParseToolArguments(QStringLiteral("sort_chats"), invalidSort).error.isEmpty());
	auto news = QJsonObject{{"feed","added"},{"from","2026-03-01"},{"to","2026-03-01"},
		{"query",{}},{"before",{}},{"limit",200}};
	const auto parsedNews = ParseToolArguments("read_news", news);
	assert(parsedNews.error.isEmpty() && parsedNews.to == parsedNews.from.addDays(1));
	for (const auto &key : news.keys()) {
		auto partial = news;
		partial.remove(key);
		assert(!ParseToolArguments("read_news", partial).error.isEmpty());
	}
	for (const auto &key : {"feed","from","to","query","before","limit"}) {
		auto invalid = news;
		invalid[key] = -1;
		assert(!ParseToolArguments("read_news", invalid).error.isEmpty());
	}
	assert(ParseToolArguments(QStringLiteral("app_state"), {}).error.isEmpty());
	assert(!ParseToolArguments(QStringLiteral("app_state"), {{"extra", 1}}).error.isEmpty());
	auto folderFind = find;
	folderFind["folder"] = "Work";
	assert(ParseToolArguments(QStringLiteral("find_chats"), folderFind).folder == "Work");
	assert(ParseToolArguments(QStringLiteral("find_chats"), folderFind).error.isEmpty());
	folderFind["folder"] = QJsonValue();
	assert(ParseToolArguments(QStringLiteral("find_chats"), folderFind).error.isEmpty());
	folderFind["folder"] = 1;
	assert(!ParseToolArguments(QStringLiteral("find_chats"), folderFind).error.isEmpty());
	folderFind["folder"] = "  ";
	assert(!ParseToolArguments(QStringLiteral("find_chats"), folderFind).error.isEmpty());
	assert(ParseToolArguments(QStringLiteral("scheduled_messages"), {{"chat", "c1"}}).error.isEmpty());
	assert(!ParseToolArguments(QStringLiteral("scheduled_messages"), {{"chat", QJsonValue()}}).error.isEmpty());
	assert(!ParseToolArguments(QStringLiteral("scheduled_messages"), {{"chat", "c1"}, {"extra", 1}}).error.isEmpty());
	const auto scheduledIndex = labels.scheduledNumber(first, 22);
	assert(scheduledIndex == 3 && labels.scheduledNumber(first, 22) == 3);
	assert(labels.scheduledMessage(scheduledIndex) == std::make_pair(first, std::int64_t(22)));
	assert(labels.scheduledMessage(1).first == nullptr);
	assert(!labels.message(first, scheduledIndex));
	assert(labels.messageNumber(first, 22) == 4);
	assert(labels.message(first, 4) == 22);
	auto restored = ToolLabels();
	restored.messages = labels.messages;
	assert(!restored.scheduledMessage(scheduledIndex).first && !restored.message(first, scheduledIndex));
	assert(ScheduledNumbers({{"messages", QJsonArray{1, 4}}}) == std::vector<int>({1, 4}));
	for (const auto values : {QJsonArray(), QJsonArray{0}, QJsonArray{1, 1}, QJsonArray{1.5}, QJsonArray{"1"}}) {
		assert(ScheduledNumbers({{"messages", values}}).empty());
	}
	assert(ScheduledNumbers({{"messages", QJsonArray{1}}, {"extra", 1}}).empty());
	assert(!ParseToolArguments(QStringLiteral("send_message"), {}).error.isEmpty());
	std::cout << "HQ AI tools argument and conversation label tests passed\n";
}

#endif // HQ_AI_TOOL_RUNTIME
