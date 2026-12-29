#include "ayu/ai/hq_ai_news.h"

#include "api/api_news_feed.h"
#include "api/api_news_settings.h"
#include "apiwrap.h"
#include "data/data_channel.h"
#include "data/data_chat_filters.h"
#include "data/data_folder.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "main/main_session.h"

#include <QtCore/QObject>
#include <QtCore/QTimer>

#include <map>
#include <set>

namespace HqAi {

// For You has no server offset. Keep only IDs to recheck each post on the next page.
struct NewsCursor {
	QString query;
	Api::NewsFeedPage page;
	bool full = false;
};

namespace {

constexpr auto kNewsScanLimit = 10000;
constexpr auto kOverviewScanLimit = 3000;
constexpr auto kForYouScanLimit = 1000;
constexpr auto kOverviewLeast = 30;
constexpr auto kOverviewSeconds = 24 * 60 * 60;

class NewsRead final
	: public QObject
	, public std::enable_shared_from_this<NewsRead> {
public:
	NewsRead(
		Main::Session *session,
		ToolArguments arguments,
		std::shared_ptr<NewsCursor> cursor,
		std::function<void(MessageSelection)> done);
	void start();
	void cancel();

private:
	void request();
	void page(const Api::NewsFeedPage &page, bool replay = false);
	void append(HistoryItem *item);
	[[nodiscard]] bool passedStart() const;
	[[nodiscard]] bool enough(bool full, bool advanced) const;
	void trimOverview();
	void finish(bool unavailable = false);

	Main::Session *_session = nullptr;
	const ToolArguments _arguments;
	const std::shared_ptr<NewsCursor> _cursor;
	std::function<void(MessageSelection)> _done;
	std::unique_ptr<Api::NewsFeed> _feed;
	MessageSelection _result;
	std::map<QString, int> _text;
	std::map<std::pair<PeerData*, std::int64_t>, int> _forward;
	std::set<FullMsgId> _seen;
	std::set<QString> _beforeText;
	std::set<std::pair<PeerData*, std::int64_t>> _beforeForward;
	rpl::lifetime _lifetime;
	int _scanned = 0;
	int _oldest = 0;
	int _dayStart = 0;
	bool _cursorFound = false;
	bool _finished = false;

};

NewsRead::NewsRead(
	Main::Session *session,
	ToolArguments arguments,
	std::shared_ptr<NewsCursor> cursor,
	std::function<void(MessageSelection)> done)
: _session(session)
, _arguments(std::move(arguments))
, _cursor(std::move(cursor))
, _done(std::move(done))
, _dayStart((_arguments.overview && !_arguments.from.isValid()
	&& _arguments.feed != u"for_you"_q)
	? int(QDateTime::currentSecsSinceEpoch() - kOverviewSeconds)
	: 0)
, _cursorFound(!_arguments.beforePost) {
	_result.overview = _arguments.overview;
}

void NewsRead::start() {
	if (_finished) {
		return;
	} else if (!NewsAvailable(_session)) {
		finish(true);
		return;
	}
	_feed = std::make_unique<Api::NewsFeed>(
		_session,
		_arguments.feed == u"for_you"_q
			? Api::NewsFeedType::ForYou
			: Api::NewsFeedType::Added,
		_arguments.feed == u"for_you"_q ? _arguments.query : QString(),
		false);
	const auto weak = weak_from_this();
	_feed->pages() | rpl::on_next([=](const Api::NewsFeedPage &value) {
		if (const auto self = weak.lock()) {
			self->page(value);
		}
	}, _lifetime);
	_feed->errors() | rpl::on_next([=] {
		if (const auto self = weak.lock()) {
			self->finish(true);
		}
	}, _lifetime);
	if (_cursor && !_cursor->page.ids.empty()) {
		page(_cursor->page, true);
	} else {
		request();
	}
}

void NewsRead::cancel() {
	if (_finished) {
		return;
	}
	_finished = true;
	_done = {};
	_lifetime.destroy();
	_feed.reset();
}

void NewsRead::request() {
	if (_finished) {
		return;
	} else if (!NewsAvailable(_session)) {
		finish(true);
		return;
	}
	_feed->requestNext(Api::kNewsFeedPerPageMax);
}

void NewsRead::page(const Api::NewsFeedPage &page, bool replay) {
	if (_finished) {
		return;
	}
	_scanned += std::max(page.units, int(page.ids.size()));
	const auto full = replay ? _cursor->full : _feed->full();
	if (_cursor && !replay) {
		_cursor->full = full;
		_cursor->page.advanced = page.advanced;
	}
	auto items = std::vector<HistoryItem*>();
	for (const auto id : page.ids) {
		if (_seen.emplace(id).second) {
			if (_cursor && !replay && _cursor->page.ids.size() < kNewsScanLimit) {
				_cursor->page.ids.push_back(id);
			}
			if (const auto item = _session->data().message(id)) {
				items.push_back(item);
			}
		}
	}
	std::stable_sort(items.begin(), items.end(), [](const auto a, const auto b) {
		return a->date() > b->date();
	});
	if (!items.empty()) {
		_oldest = items.back()->date();
	}
	for (const auto item : items) {
		if (!_cursorFound) {
			_cursorFound = (item->history() == _arguments.beforeChannel
				&& item->id.bare == _arguments.beforePost);
			if (Allowed(item)) {
				_beforeText.emplace(item->originalText().text.simplified());
				_beforeForward.emplace(item->originalSender(), item->originalId().bare);
			}
			continue;
		}
		append(item);
	}
	const auto limit = std::clamp(_arguments.limit, 1, 200);
	if (enough(full, page.advanced)) {
		const auto passed = passedStart();
		std::stable_sort(_result.messages.begin(), _result.messages.end(),
			[](const Message &a, const Message &b) { return a.time > b.time; });
		if (_arguments.overview) {
			_result.droppedOlder = !full && !passed;
			trimOverview();
		} else {
			_result.droppedOlder = (!full && !passed)
				|| int(_result.messages.size()) > limit;
			if (int(_result.messages.size()) > limit) {
				_result.messages.resize(limit);
			}
		}
		if (!_cursorFound) {
			_result.error = u"News cursor was not found. Read again without before."_q;
		}
		finish();
	} else {
		const auto weak = weak_from_this();
		QTimer::singleShot(0, this, [=] {
			if (const auto self = weak.lock()) {
				self->request();
			}
		});
	}
}

// Only the added channels come in the order of time.
bool NewsRead::passedStart() const {
	const auto start = _dayStart ? qint64(_dayStart)
		: _arguments.from.isValid() ? _arguments.from.toSecsSinceEpoch() : 0;
	return start && _oldest && _oldest < start && _arguments.feed != u"for_you"_q;
}

bool NewsRead::enough(bool full, bool advanced) const {
	const auto count = int(_result.messages.size());
	if (full || !advanced) {
		return true;
	} else if (!_arguments.overview) {
		return count >= std::clamp(_arguments.limit, 1, 200)
			|| _scanned >= kNewsScanLimit || (_cursorFound && passedStart());
	} else if (_arguments.feed == u"for_you"_q) {
		return count >= kNewsOverviewLimit || _scanned >= kForYouScanLimit;
	}
	return _scanned >= kOverviewScanLimit
		|| (passedStart() && (!_dayStart || count >= kOverviewLeast));
}

// The last day, or the newest posts when the day was quiet.
void NewsRead::trimOverview() {
	auto &messages = _result.messages;
	if (_dayStart) {
		const auto start = QDateTime::fromSecsSinceEpoch(_dayStart).toString(Qt::ISODate);
		const auto day = int(std::partition_point(messages.begin(), messages.end(),
			[&](const Message &message) { return message.time >= start; }) - messages.begin());
		const auto count = std::max(day, kOverviewLeast);
		if (int(messages.size()) > count) {
			messages.resize(count);
		}
		_result.since = (day < kOverviewLeast && !messages.empty())
			? messages.back().time : start;
	} else if (_arguments.from.isValid()) {
		_result.since = _arguments.from.toLocalTime().toString(Qt::ISODate);
	} else if (!messages.empty()) {
		_result.since = messages.back().time;
	}
}

void NewsRead::append(HistoryItem *item) {
	const auto history = item->history();
	const auto channel = history->peer->asChannel();
	if (!channel || !channel->isBroadcast() || channel->isForbidden() || !Allowed(item)
		|| (_arguments.publicOnly && !PublicNewsChannel(history))) {
		return;
	}
	const auto time = QDateTime::fromSecsSinceEpoch(item->date());
	if ((_arguments.from.isValid() && time < _arguments.from)
		|| (_arguments.to.isValid() && time >= _arguments.to)) {
		return;
	}
	const auto text = item->originalText().text.trimmed();
	if (text.isEmpty() || (!_arguments.query.isEmpty()
		&& !text.contains(_arguments.query, Qt::CaseInsensitive))) {
		return;
	}
	auto duplicate = -1;
	const auto key = text.simplified();
	const auto origin = std::pair(item->originalSender(), item->originalId().bare);
	if (_beforeText.contains(key)
		|| (origin.first && origin.second && _beforeForward.contains(origin))) {
		return;
	}
	const auto found = _text.find(key);
	if (found != _text.end()) {
		duplicate = found->second;
	}
	if (origin.first && origin.second) {
		const auto forwarded = _forward.find(origin);
		if (forwarded != _forward.end()) {
			duplicate = forwarded->second;
		}
	}
	const auto makeMessage = [&] {
		auto result = Message();
		result.id = item->id.bare;
		result.author = history->peer->name();
		result.time = time.toLocalTime().toString(Qt::ISODate);
		result.text = text;
		result.channels = { history };
		if (origin.first && origin.second) {
			result.newsOrigin = u"%1:%2"_q.arg(origin.first->id.value).arg(origin.second);
		}
		return result;
	};
	if (duplicate >= 0) {
		auto &message = _result.messages[duplicate];
		if (std::find(message.channels.begin(), message.channels.end(), history)
			== message.channels.end()) {
			message.channels.push_back(history);
		}
		if (PublicNewsChannel(history) && !PublicNewsChannel(message.channels.front())) {
			auto channels = std::move(message.channels);
			std::rotate(channels.begin(),
				std::find(channels.begin(), channels.end(), history),
				channels.end());
			message = makeMessage();
			message.channels = std::move(channels);
		}
	} else {
		duplicate = int(_result.messages.size());
		_result.messages.push_back(makeMessage());
	}
	_text.emplace(key, duplicate);
	if (origin.first && origin.second) {
		_forward.emplace(origin, duplicate);
	}
}

void NewsRead::finish(bool unavailable) {
	if (_finished) {
		return;
	}
	_finished = true;
	_result.unavailable = unavailable;
	if (unavailable) {
		_result.messages.clear();
	} else {
		for (auto &message : _result.messages) {
			for (const auto history : message.channels) {
				if (std::find(_result.chats.begin(), _result.chats.end(), history)
					== _result.chats.end()) {
					_result.chats.push_back(history);
				}
			}
			message.chat = int(std::find(_result.chats.begin(),
				_result.chats.end(), message.channels.front()) - _result.chats.begin()) + 1;
		}
	}
	_lifetime.destroy();
	auto done = std::move(_done);
	QTimer::singleShot(0, [self = shared_from_this()] {
		self->_feed.reset();
	});
	done(std::move(_result));
}

} // namespace

bool NewsAvailable(Main::Session *session) {
	return session && Api::NewsAvailable(session);
}

int AddedNewsCount(Main::Session *session) {
	if (!NewsAvailable(session)) {
		return 0;
	}
	const auto &sources = session->api().newsSettings().sources();
	if (!sources) {
		session->api().newsSettings().reload();
		return -1;
	}
	auto result = 0;
	session->data().enumerateBroadcasts([&](not_null<ChannelData*> channel) {
		const auto history = session->data().history(channel).get();
		if (!Allowed(history) || channel->isForbidden()
			|| (sources->excludeArchive && history->folder())) {
			return;
		}
		auto selected = channel->inNews() || channel->amIn();
		if (!selected) {
			for (const auto &filter : session->data().chatsFilters().list()) {
				if (sources->filterIds.contains(filter.id()) && filter.contains(history)) {
					selected = true;
					break;
				}
			}
		}
		if (selected) {
			++result;
		}
	});
	return result;
}

std::function<void()> ReadNews(
		Main::Session *session,
		const ToolArguments &arguments,
		std::function<void(MessageSelection)> done,
		std::shared_ptr<NewsCursor> *cursor) {
	auto pages = std::shared_ptr<NewsCursor>();
	if (cursor && arguments.feed == u"for_you"_q) {
		if (!arguments.beforePost || !*cursor || (*cursor)->query != arguments.query) {
			*cursor = std::make_shared<NewsCursor>();
			(*cursor)->query = arguments.query;
		}
		pages = *cursor;
	}
	const auto read = std::make_shared<NewsRead>(session, arguments, std::move(pages), std::move(done));
	if (session) {
		session->lifetime().add([weak = std::weak_ptr(read)] {
			if (const auto self = weak.lock()) {
				self->cancel();
			}
		});
	}
	QTimer::singleShot(0, read.get(), [weak = std::weak_ptr(read)] {
		if (const auto self = weak.lock()) {
			self->start();
		}
	});
	return [read] { read->cancel(); };
}

} // namespace HqAi
