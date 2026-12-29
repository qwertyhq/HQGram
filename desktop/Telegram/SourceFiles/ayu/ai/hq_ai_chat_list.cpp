#include "ayu/ai/hq_ai_chat_list.h"

#include "apiwrap.h"
#include "ayu/ai/hq_ai_chat_list_logic.h"
#include "data/data_folder.h"
#include "data/data_session.h"
#include "dialogs/dialogs_main_list.h"
#include "main/main_session.h"

#include <QtCore/QElapsedTimer>
#include <QtCore/QPointer>
#include <QtCore/QTimer>

#include <map>

namespace HqAi {
namespace {

struct Loading {
	QTimer timer;
	QElapsedTimer elapsed;
	ListProgress progress;
	std::vector<std::function<void(bool)>> callbacks;
	bool blocked = false;
};

std::map<Main::Session*, Loading> Lists;

ListStep Step(Main::Session *session, Loading *state = nullptr) {
	const auto main = session->data().chatsList();
	const auto folder = session->data().folder(Data::Folder::kId);
	const auto archive = folder->chatsList();
	const auto delay = std::max(session->api().dialogsRequestDelay(nullptr),
		session->api().dialogsRequestDelay(folder));
	const auto count = main->indexed()->size() + archive->indexed()->size();
	const auto elapsed = state ? state->elapsed.elapsed() : 0;
	if (state) {
		state->progress.observe(count, elapsed, delay);
	}
	return NextListStep(count, main->loaded(), archive->loaded(), elapsed, delay,
		state ? state->progress.idle(elapsed) : 0);
}

void Advance(Main::Session *session, Loading &state) {
	const auto step = Step(session, &state);
	if (step != ListStep::More) {
		state.timer.stop();
		for (const auto &done : std::exchange(state.callbacks, {})) {
			done(step == ListStep::Complete);
		}
		return;
	}
	if (!session->data().chatsList()->loaded() && !session->api().dialogsRequestDelay(nullptr)) {
		if (state.blocked) {
			session->api().requestMoreBlockedByDateDialogs();
		} else {
			session->api().requestDialogs();
		}
	}
	const auto folder = session->data().folder(Data::Folder::kId);
	if (!folder->chatsList()->loaded() && !session->api().dialogsRequestDelay(folder)) {
		session->api().requestDialogs(folder);
	}
}

} // namespace

bool ChatListComplete(Main::Session *session) {
	return Step(session) == ListStep::Complete;
}

void LoadChatList(
		QObject *context,
		Main::Session *session,
		std::function<void(bool)> done) {
	const auto [it, created] = Lists.try_emplace(session);
	auto &state = it->second;
	state.callbacks.push_back([guard = QPointer<QObject>(context), done = std::move(done)](
			bool complete) {
		if (guard) {
			done(complete);
		}
	});
	if (state.timer.isActive()) {
		return;
	}
	if (created) {
		session->lifetime().add([=] { Lists.erase(session); });
		session->api().dialogsLoadBlockedByDate() | rpl::on_next([&state](bool blocked) {
			state.blocked = blocked;
		}, session->lifetime());
		QObject::connect(&state.timer, &QTimer::timeout, [session, &state] {
			Advance(session, state);
		});
	}
	state.progress = {};
	state.elapsed.start();
	state.timer.start(200);
	Advance(session, state);
}

} // namespace HqAi
