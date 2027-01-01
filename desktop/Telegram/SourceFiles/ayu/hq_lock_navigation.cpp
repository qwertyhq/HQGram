#include "ayu/hq_lock_navigation.h"

#include "ayu/hq_lock.h"
#include "ayu/hq_unlock.h"
#include "ayu/ui/message_history/history_section.h"
#include "base/weak_ptr.h"
#include "data/data_channel.h"
#include "data/data_forum_topic.h"
#include "data/data_saved_sublist.h"
#include "data/data_session.h"
#include "history/admin_log/history_admin_log_section.h"
#include "history/history.h"
#include "history/view/history_view_chat_section.h"
#include "history/view/history_view_pinned_section.h"
#include "history/view/history_view_scheduled_section.h"
#include "history/view/history_view_secret_section.h"
#include "history/view/history_view_welcome_messages_section.h"
#include "info/info_content_widget.h"
#include "info/info_memento.h"
#include "main/main_session.h"
#include "window/window_session_controller.h"
#include "window/window_separate_id.h"
#include "window/window_controller.h"

#include <map>

namespace AyuLock {
namespace {

struct Pending {
	PeerId peer;
	Fn<void()> retry;
	bool verifying = false;
};

std::map<Window::SessionController*, std::shared_ptr<Pending>> PendingChecks;

PeerData *MementoPeer(
		not_null<Window::SessionController*> controller,
		not_null<Window::SectionMemento*> memento) {
	if (const auto chat = dynamic_cast<HistoryView::ChatMemento*>(memento.get())) {
		return chat->id().history->peer;
	} else if (const auto secret = dynamic_cast<HistoryView::SecretMemento*>(
			memento.get())) {
		return secret->history()->peer;
	} else if (const auto pinned = dynamic_cast<HistoryView::PinnedMemento*>(
			memento.get())) {
		return pinned->getThread()->owningHistory()->peer;
	} else if (const auto scheduled = dynamic_cast<HistoryView::ScheduledMemento*>(
			memento.get())) {
		return scheduled->getHistory()->peer;
	} else if (const auto welcome = dynamic_cast<HistoryView::WelcomeMessagesMemento*>(
			memento.get())) {
		return welcome->getHistory()->peer;
	} else if (const auto log = dynamic_cast<AdminLog::SectionMemento*>(
			memento.get())) {
		return log->getChannel();
	} else if (const auto archive = dynamic_cast<MessageHistory::SectionMemento*>(
			memento.get())) {
		return archive->getPeer();
	} else if (const auto info = dynamic_cast<Info::Memento*>(memento.get())) {
		if (!info->stackSize()) {
			return nullptr;
		}
		const auto content = info->content();
		if (const auto peer = content->peer()) {
			return peer;
		} else if (const auto peer = content->storiesPeer()) {
			return peer;
		} else if (const auto peer = content->giftsPeer()) {
			return peer;
		} else if (const auto peer = content->musicPeer()) {
			return peer;
		} else if (const auto peer = content->starrefPeer()) {
			return peer;
		}
		const auto context = content->pollContextId()
			? content->pollContextId()
			: content->reactionsContextId();
		return context.peer
			? controller->session().data().peer(context.peer).get()
			: content->statisticsTag().peer;
	} else if (dynamic_cast<Info::MoveMemento*>(memento.get())) {
		const auto thread = controller->windowId().thread;
		return thread
			? thread->owningHistory()->peer.get()
			: controller->activeChatCurrent().peer();
	} else if (const auto topic = memento->topicForRemoveRequests()) {
		return topic->history()->peer;
	} else if (const auto sublist = memento->sublistForRemoveRequests()) {
		return sublist->owningHistory()->peer;
	}
	return nullptr;
}

} // namespace

bool CheckNavigation(
		not_null<Window::SessionController*> controller,
		PeerData *peer,
		Fn<void()> retry) {
	if (!peer || !Closed(peer)) {
		if (peer && Locked(peer)) {
			Open(peer);
		}
		const auto i = PendingChecks.find(controller);
		if (i != PendingChecks.end()) {
			i->second->peer = PeerId();
			i->second->retry = nullptr;
		}
		return false;
	} else if (controller->window().locked()) {
		return true;
	}
	auto &slot = PendingChecks[controller];
	if (!slot) {
		slot = std::make_shared<Pending>();
		controller->lifetime().add([controller] {
			PendingChecks.erase(controller);
		});
	}
	const auto state = slot;
	state->peer = peer->id;
	state->retry = std::move(retry);
	if (state->verifying) {
		return true;
	}
	state->verifying = true;
	Verify(controller, crl::guard(controller, [=] {
		state->verifying = false;
		const auto id = base::take(state->peer);
		auto retry = base::take(state->retry);
		if (!id || !retry) {
			return;
		}
		const auto peer = controller->session().data().peer(id);
		Open(peer);
		if (!Closed(peer)) {
			retry();
		}
	}), crl::guard(controller, [=] {
		state->verifying = false;
		state->peer = PeerId();
		state->retry = nullptr;
	}));
	return true;
}

bool CheckNavigation(
		not_null<Window::SessionController*> controller,
		const std::shared_ptr<Window::SectionMemento> &memento,
		Fn<void()> retry) {
	const auto thread = memento->topicForRemoveRequests()
		? base::weak_ptr<Data::Thread>(memento->topicForRemoveRequests())
		: base::weak_ptr<Data::Thread>(memento->sublistForRemoveRequests());
	return CheckNavigation(controller, MementoPeer(controller, memento.get()), [=] {
		if (!thread.null() && !thread) {
			return;
		}
		const auto info = dynamic_cast<Info::Memento*>(memento.get());
		if (!info || info->stackSize()) {
			retry();
		}
	});
}

} // namespace AyuLock
