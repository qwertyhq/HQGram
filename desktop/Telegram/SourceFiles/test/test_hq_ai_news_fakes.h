#pragma once

#include "ayu/ai/hq_ai_tools.h"
#include <QtCore/QTimer>
#include <algorithm>
#include <functional>
#include <map>
#include <set>
#include <memory>
#include <optional>

template <typename T> using not_null = T;
inline QString operator""_q(const char16_t *value, std::size_t count) {
 return QString::fromUtf16(value, int(count));
}
namespace rpl {
struct lifetime {
 std::vector<std::shared_ptr<bool>> active;
 std::vector<std::function<void()>> cleanup;
 void destroy() {
  for (auto flag : active) *flag = false;
  active.clear();
  auto callbacks = std::move(cleanup);
  for (auto &callback : callbacks) callback();
 }
 ~lifetime() { destroy(); }
 template <typename F> void add(F callback) { cleanup.push_back(std::move(callback)); }
};
template <typename T> struct producer {
 using Callback = std::function<void(const T&)>;
 std::shared_ptr<std::vector<std::pair<std::shared_ptr<bool>, Callback>>> callbacks
  = std::make_shared<std::vector<std::pair<std::shared_ptr<bool>, Callback>>>();
 void fire(const T &value) {
  auto copy = *callbacks;
  for (auto &[flag, callback] : copy) if (*flag) callback(value);
 }
};
template <typename F> struct observer { F callback; lifetime *owner; };
template <typename F> observer<F> on_next(F callback, lifetime &owner) {
 return {std::move(callback), &owner};
}
template <typename T, typename F> void operator|(producer<T> source, observer<F> observer) {
 auto flag = std::make_shared<bool>(true);
 observer.owner->active.push_back(flag);
 source.callbacks->push_back({flag, [callback = std::move(observer.callback)](const T &value) {
  if constexpr (std::is_invocable_v<F, const T&>) callback(value);
  else callback();
 }});
}
}
struct MsgId {
 std::int64_t bare = 0;
 MsgId(std::int64_t value = 0) : bare(value) {}
 explicit operator bool() const { return bare != 0; }
 auto operator<=>(const MsgId&) const = default;
};
struct FullMsgId { int peer = 0; MsgId msg; auto operator<=>(const FullMsgId&) const = default; };
struct ChannelData;
struct PeerId {
 int value = 0;
 PeerId(int id = 0) : value(id) {}
};
struct PeerData {
 PeerId id;
 QString title;
 ChannelData *channel = nullptr;
 ChannelData *asChannel() { return channel; }
 QString name() const { return title; }
 bool isBroadcast() const { return channel != nullptr; }
};
struct ChannelData : PeerData {
 bool member = false;
 bool added = false;
 bool forbidden = false;
 QString handle;
 bool amIn() const { return member; }
 bool inNews() const { return added; }
 bool isForbidden() const { return forbidden; }
 QString username() const { return handle; }
};
class History {
public:
 PeerData *peer = nullptr;
 bool allowed = true;
 bool archived = false;
 void *folder() const { return archived ? (void*)this : nullptr; }
};
struct Text { QString text; };
class HistoryItem {
public:
 MsgId id;
 History *source = nullptr;
 PeerData *original = nullptr;
 MsgId originalPost;
 QString text;
 bool allowed = true;
 int when = 100;
 History *history() const { return source; }
 int date() const { return when; }
 Text originalText() const { return {text}; }
 PeerData *originalSender() const { return original; }
 MsgId originalId() const { return originalPost; }
};
namespace Data {
struct ChatFilter {
 int number = 0;
 std::set<History*> histories;
 int id() const { return number; }
 bool contains(History *history) const { return histories.contains(history); }
};
struct ChatFilters {
 std::vector<ChatFilter> filters;
 const auto &list() const { return filters; }
};
struct Session {
 std::vector<ChannelData*> channels;
 std::map<PeerData*, History*> histories;
 std::map<FullMsgId, HistoryItem*> messages;
 ChatFilters filters;
 template <typename F> void enumerateBroadcasts(F callback) {
  for (auto channel : channels) callback(channel);
 }
 struct Pointer { History *value = nullptr; History *get() const { return value; } };
 Pointer history(PeerData *peer) { return {histories.at(peer)}; }
 HistoryItem *message(FullMsgId id) {
  auto i = messages.find(id);
  return i == messages.end() ? nullptr : i->second;
 }
 ChatFilters &chatsFilters() { return filters; }
};
}
namespace Api {
inline constexpr auto kNewsFeedPerPageMax = 200;
enum class NewsFeedType { ForYou, Added };
struct NewsAddedSources { std::set<int> filterIds; bool excludeArchive = false; };
struct NewsSettings {
 std::optional<NewsAddedSources> value = NewsAddedSources();
 const auto &sources() const { return value; }
 void reload() {}
};
struct NewsFeedPage { std::vector<FullMsgId> ids; int units = 0; bool advanced = false; };
struct NewsBatch { NewsFeedPage page; bool full = false; bool failure = false; };
inline std::vector<NewsBatch> Batches;
inline std::vector<NewsFeedType> Requests;
inline int ReadMarks = 0;
inline int Ads = 0;
inline bool Available = true;
class NewsFeed {
public:
 NewsFeed(Main::Session*, NewsFeedType type, const QString&, bool applyReadMark = true)
 : _type(type), _applyReadMark(applyReadMark) {}
 void requestNext(int) {
  Requests.push_back(_type);
  QTimer::singleShot(0, &_context, [this] {
   if (Batches.empty()) { _full = true; _pages.fire({}); return; }
   auto batch = Batches.front(); Batches.erase(Batches.begin());
   _full = batch.full;
   if (batch.failure) _errors.fire(0);
   else { if (_applyReadMark) ++ReadMarks; _pages.fire(batch.page); }
  });
 }
 bool full() const { return _full; }
 auto pages() const { return _pages; }
 auto errors() const { return _errors; }
private:
 NewsFeedType _type;
 bool _applyReadMark = true;
 bool _full = false;
 QObject _context;
 rpl::producer<NewsFeedPage> _pages;
 rpl::producer<int> _errors;
};
inline bool NewsAvailable(Main::Session*) { return Available; }
}
struct ApiWrap {
 Api::NewsSettings settings;
 Api::NewsSettings &newsSettings() { return settings; }
};
namespace Main {
class Session {
public:
 Data::Session dataValue;
 ApiWrap apiValue;
 rpl::lifetime life;
 Data::Session &data() { return dataValue; }
 ApiWrap &api() { return apiValue; }
 rpl::lifetime &lifetime() { return life; }
};
}
