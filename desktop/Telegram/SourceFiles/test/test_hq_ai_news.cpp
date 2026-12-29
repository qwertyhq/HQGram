#include "test_hq_ai_news_fakes.h"
#include "ayu/ai/hq_ai_news.h"
#include <QtCore/QCoreApplication>
#include <cassert>
#include <iostream>

namespace HqAi {
bool Allowed(History *history) { return history && history->allowed; }
bool Allowed(HistoryItem *item) { return item && item->allowed && Allowed(item->source); }
bool PublicNewsChannel(History *history) {
 return Allowed(history) && history->peer->asChannel()
  && !history->peer->asChannel()->username().isEmpty();
}
}

int main(int argc, char *argv[]) {
 QCoreApplication app(argc, argv);
 auto session = Main::Session();
 auto channels = std::vector<ChannelData>(5);
 auto histories = std::vector<History>(5);
 for (auto i = 0; i != 5; ++i) {
  auto &channel = channels[i];
  channel.id = i + 1; channel.channel = &channel;
  channel.title = QString("Channel %1").arg(i);
  channel.handle = i == 0 ? QString() : QString("channel%1").arg(i);
  channel.member = i < 2; channel.added = i == 2;
  histories[i].peer = &channel;
  session.data().channels.push_back(&channel);
  session.data().histories[&channel] = &histories[i];
 }
 auto posts = std::vector<HistoryItem>(8);
 for (auto i = 0; i != 8; ++i) {
  posts[i].id = i + 1;
  posts[i].source = &histories[i % 5];
  posts[i].text = QString("Post %1").arg(i);
  posts[i].when = 1000 - i;
  session.data().messages[FullMsgId{i % 5 + 1, i + 1}] = &posts[i];
 }
 auto checks = 0;
 auto run = [&](HqAi::ToolArguments args, std::shared_ptr<HqAi::NewsCursor> *cursor = nullptr) {
  auto result = HqAi::MessageSelection();
  auto done = false;
  auto cancel = HqAi::ReadNews(&session, args, [&](auto value) {
   result = std::move(value); done = true;
  }, cursor);
  for (auto i = 0; !done && i != 100; ++i) app.processEvents();
  assert(done); ++checks;
  return result;
 };
 auto args = HqAi::ToolArguments(); args.feed = "added"; args.limit = 200;
 Api::Batches = {{{{{1, 1}, {2, 2}, {3, 3}}, 3, true}, true}};
 auto result = run(args);
 assert(result.messages.size() == 3 && result.chats.size() == 3);
 assert(result.messages[0].id == 1 && result.messages[0].channels[0] == &histories[0]);
 assert(Api::ReadMarks == 0 && Api::Ads == 0);
 args.feed = "for_you";
 Api::Batches = {{{{{5, 5}, {4, 4}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 2 && Api::Requests.back() == Api::NewsFeedType::ForYou);
 assert(result.messages[0].id == 4 && result.messages[1].id == 5);
 auto cursor = std::shared_ptr<HqAi::NewsCursor>();
 args.limit = 1;
 Api::Batches = {{{{{3, 3}, {4, 4}, {5, 5}}, 3, true}, true}};
 result = run(args, &cursor);
 assert(result.messages.front().id == 3 && result.droppedOlder);
 const auto count = Api::Requests.size();
 args.beforeChannel = &histories[2]; args.beforePost = 3;
 posts[3].allowed = false;
 result = run(args, &cursor);
 assert(result.messages.size() == 1 && result.messages.front().id == 5);
 assert(!result.droppedOlder && Api::Requests.size() == count);
 posts[3].allowed = true;
 args.beforeChannel = nullptr; args.beforePost = 0; args.limit = 200;
 posts[1].text = posts[0].text;
 Api::Batches = {{{{{1, 1}, {2, 2}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].channels.size() == 2);
 assert(result.messages[0].channels.front() == &histories[1] && result.messages[0].id == 2);
 posts[1].when = 996;
 Api::Batches = {{{{{1, 1}, {2, 2}, {3, 3}}, 3, true}, true}};
 result = run(args);
 assert(result.messages.size() == 2 && result.messages[0].id == 3 && result.messages[1].id == 2);
 posts[1].when = 999;
 posts[1].text = "Changed forwarded text";
 posts[0].original = &channels[4]; posts[0].originalPost = 555;
 posts[1].original = &channels[4]; posts[1].originalPost = 555;
 Api::Batches = {{{{{1, 1}, {2, 2}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].channels.size() == 2);
 args.publicOnly = true;
 Api::Batches = {{{{{1, 1}, {2, 2}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].channels == std::vector<History*>{&histories[1]});
 args.publicOnly = false;
 histories[0].allowed = false; posts[1].allowed = false;
 Api::Batches = {{{{{1, 1}, {2, 2}, {3, 3}}, 3, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].id == 3);
 histories[0].allowed = true; posts[1].allowed = true;
 channels[0].forbidden = true;
 Api::Batches = {{{{{1, 1}, {3, 3}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].id == 3);
 channels[0].forbidden = false;
 args.query = "Post 3";
 Api::Batches = {{{{{1, 1}, {2, 2}, {4, 4}}, 3, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].id == 4);
 args.query.clear(); args.from = QDateTime::fromSecsSinceEpoch(997); args.to = QDateTime::fromSecsSinceEpoch(999);
 Api::Batches = {{{{{1, 1}, {3, 3}, {4, 4}, {5, 5}}, 4, true}, true}};
 result = run(args);
 assert(result.messages.size() == 2 && result.messages[0].id == 3 && result.messages[1].id == 4);
 args.from = {}; args.to = {}; args.limit = 1;
 args.beforeChannel = &histories[1]; args.beforePost = 2;
 Api::Batches = {{{{{1, 1}, {2, 2}}, 2, true}, false}, {{{{3, 3}, {4, 4}}, 2, true}, false}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].id == 3 && result.droppedOlder);
 args.limit = 200;
 posts[5].text = posts[1].text;
 Api::Batches = {{{{{1, 1}, {2, 2}}, 2, true}, false}, {{{{1, 6}, {3, 3}}, 2, true}, true}};
 result = run(args);
 assert(result.messages.size() == 1 && result.messages[0].id == 3);
 args.beforePost = 999;
 Api::Batches = {{{{{3, 3}}, 1, true}, true}};
 result = run(args);
 assert(!result.error.isEmpty() && result.messages.empty());
 args.beforePost = 0; args.beforeChannel = nullptr;
 Api::Batches = {{{{{3, 3}}, 1, true}, false}, {{{{3, 3}}, 1, false}, false}};
 result = run(args);
 assert(result.messages.size() == 1 && result.droppedOlder);
 Api::Batches = {{{{}, 0, false}, true}};
 result = run(args);
 assert(result.messages.empty() && !result.unavailable && result.error.isEmpty());
 Api::Available = false;
 result = run(args);
 assert(result.unavailable);
 Api::Available = true;
 Api::Batches = {{{{}, 0, false}, false, true}};
 result = run(args);
 assert(result.unavailable);
 Api::Batches = {{{{{3, 3}}, 1, true}, true}};
 auto called = false;
 auto cancel = HqAi::ReadNews(&session, args, [&](auto) { called = true; });
 cancel(); app.processEvents(); app.processEvents();
 assert(!called); ++checks;
 assert(HqAi::AddedNewsCount(&session) == 3); ++checks;
 histories[1].archived = true;
 session.api().settings.value->excludeArchive = true;
 assert(HqAi::AddedNewsCount(&session) == 2); ++checks;
 session.api().settings.value->filterIds.insert(9);
 session.data().filters.filters = {{9, {&histories[4]}}};
 assert(HqAi::AddedNewsCount(&session) == 3); ++checks;
 session.api().settings.value.reset();
 assert(HqAi::AddedNewsCount(&session) < 0); ++checks;
 called = false;
 const auto requests = Api::Requests.size();
 auto pending = HqAi::ReadNews(&session, args, [&](auto) { called = true; });
 session.life.destroy(); app.processEvents(); app.processEvents();
 assert(!called && Api::Requests.size() == requests); ++checks;
 {
  auto other = Main::Session();
  for (auto i = 0; i != 5; ++i) {
   other.data().channels.push_back(&channels[i]);
   other.data().histories[&channels[i]] = &histories[i];
  }
  const auto now = int(QDateTime::currentSecsSinceEpoch());
  auto list = std::vector<HistoryItem>(700);
  const auto fill = [&](int first, int count, int start, int step) {
   auto page = Api::NewsFeedPage();
   for (auto i = first; i != first + count; ++i) {
    list[i] = HistoryItem();
    list[i].id = i + 1; list[i].source = &histories[i % 5];
    list[i].text = QString("Overview %1").arg(i); list[i].when = start - (i - first) * step;
    other.data().messages[FullMsgId{i % 5 + 1, i + 1}] = &list[i];
    page.ids.push_back(FullMsgId{i % 5 + 1, i + 1});
   }
   page.units = count; page.advanced = true;
   return page;
  };
  const auto read = [&](HqAi::ToolArguments value) {
   auto result = HqAi::MessageSelection();
   auto done = false;
   auto cancel = HqAi::ReadNews(&other, value, [&](auto got) { result = std::move(got); done = true; });
   for (auto i = 0; !done && i != 200; ++i) app.processEvents();
   assert(done); ++checks;
   return result;
  };
  auto all = HqAi::ToolArguments(); all.feed = "added"; all.limit = 5; all.overview = true;
  const auto day = 24 * 60 * 60;
  // Three pages: the third passes the last day, the fourth is not asked.
  Api::Batches = {{fill(0, 200, now, 60), false}, {fill(200, 200, now - 12000, 60), false},
   {fill(400, 200, now - day + 6000, 60), false}, {fill(600, 100, now - 2 * day, 60), false}};
  auto got = read(all);
  assert(Api::Batches.size() == 1 && got.overview && !got.droppedOlder);
  assert(got.messages.size() >= 498 && got.messages.size() <= 502 && !got.since.isEmpty());
  // A quiet day keeps the newest thirty.
  Api::Batches = {{fill(0, 10, now, 60), false}, {fill(200, 100, now - 3 * day, 60), true}};
  got = read(all);
  assert(got.messages.size() == 30 && got.since == got.messages.back().time);
  // The given start stops the paging, also outside of an overview.
  for (const auto overview : { true, false }) {
   all.overview = overview; all.limit = 200;
   all.from = QDateTime::fromSecsSinceEpoch(now - 3000);
   Api::Batches = {{fill(0, 100, now, 60), false}, {fill(200, 100, now - 6000, 60), false}};
   got = read(all);
   assert(Api::Batches.size() == 1 && got.messages.size() == 51 && !got.droppedOlder);
  }
  auto spread = std::vector<HqAi::Message>();
  for (auto i = 0; i != 10; ++i) {
   auto message = HqAi::Message(); message.id = i; message.channels = {&histories[i < 7 ? 0 : i - 6]};
   spread.push_back(message);
  }
  spread = HqAi::SpreadNews(std::move(spread), 5);
  auto ids = std::vector<int>();
  for (const auto &message : spread) ids.push_back(int(message.id));
  assert((ids == std::vector<int>{0, 7, 8, 9, 1})); ++checks;
 }
 std::cout << "hq_ai_news " << checks << " scenarios passed\n";
}
