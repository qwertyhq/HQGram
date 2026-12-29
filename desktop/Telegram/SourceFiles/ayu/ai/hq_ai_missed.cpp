#include "ayu/ai/hq_ai_boxes.h"

#include "apiwrap.h"
#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_answer.h"
#include "ayu/ai/hq_ai_chat_list.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_digest.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/ai/hq_ai_missed_logic.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/hq_lang.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "boxes/peer_list_controllers.h"
#include "data/data_changes.h"
#include "data/data_folder.h"
#include "data/data_forum.h"
#include "data/data_forum_topic.h"
#include "data/data_replies_list.h"
#include "data/data_user.h"
#include "data/data_session.h"
#include "dialogs/dialogs_main_list.h"
#include "dialogs/dialogs_row.h"
#include "history/history.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "ui/controls/sub_tabs.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/text/text_entity.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/multi_select.h"
#include "ui/wrap/padding_wrap.h"
#include "ui/wrap/slide_wrap.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_chat.h"
#include "styles/style_chat_helpers.h"
#include "styles/style_info.h" // defaultSubTabs.
#include "styles/style_settings.h"

#include <QtCore/QPointer>
#include <QtCore/QTimer>

#include <algorithm>
#include <map>

namespace HqAi {
namespace {

constexpr auto kMissedRefresh = 200;
constexpr auto kMissedTopicsWait = 15000;

class MissedList final : public PeerListController {
public:
	MissedList(not_null<Main::Session*> session, Fn<void()> changed)
	: _session(session)
	, _changed(std::move(changed)) {
	}

	Main::Session &session() const override {
		return *_session;
	}

	void prepare() override {
		delegate()->peerListSetHideEmpty(true);
	}

	void rowClicked(not_null<PeerListRow*> row) override {
		delegate()->peerListSetRowChecked(row, !row->checked());
		_changed();
	}

private:
	const not_null<Main::Session*> _session;
	const Fn<void()> _changed;

};

struct MissedSection {
	MissedKind kind = MissedKind::People;
	Ui::SlideWrap<Ui::VerticalLayout> *gap = nullptr;
	Ui::SlideWrap<Ui::VerticalLayout> *wrap = nullptr;
	Ui::SlideWrap<Ui::VerticalLayout> *header = nullptr;
	Ui::LinkButton *all = nullptr;
	PeerListContent *list = nullptr;
};

struct MissedChat {
	not_null<History*> history;
	MissedUnread unread;
};

struct MissedState {
	Ui::GenericBox *box = nullptr;
	Main::Session *session = nullptr;
	Ui::FlatLabel *total = nullptr;
	Ui::SlideWrap<Ui::SubTabs> *tabs = nullptr;
	Fn<void(QString)> status;
	Fn<void(QString)> note;
	std::vector<MissedSection> sections;
	std::map<PeerData*, MissedUnread> unread;
	std::map<History*, Data::Forum*> forums;
	QStringList query;
	std::optional<MissedKind> tab;
	std::vector<MissedTab> shownTabs;
	MissedCounts forbidden = {};
	rpl::variable<QString> all;
	Fn<void()> refresh;
	QDateTime deadline;
	Data::Forum *loadingForum = nullptr;
	bool complete = false;
	bool scheduled = false;
	bool loading = true;
	bool waiting = true;
	bool touched = false;
};

MissedKind Kind(not_null<History*> history) {
	const auto user = history->peer->asUser();
	return MissedGroup(
		user != nullptr,
		user && user->isBot(),
		history->peer->isBroadcast());
}

QString SectionTitle(MissedKind kind) {
	switch (kind) {
	case MissedKind::People: return Text("People", "Люди");
	case MissedKind::Groups: return Text("Groups", "Группы");
	case MissedKind::Channels: return Text("Channels", "Каналы");
	case MissedKind::Bots: return Text("Bots", "Боты");
	}
	Unexpected("Missed chat kind");
}

QString TabId(std::optional<MissedKind> kind) {
	return kind ? QString::number(int(*kind)) : u"all"_q;
}

// A group with topics is one chat here, all its unread topics are read.
MissedUnread CountUnread(not_null<History*> history) {
	const auto forum = history->peer->forum();
	if (!forum) {
		return HasUnread(history, 0)
			? MissedUnread{ .messages = history->unreadCount() }
			: MissedUnread();
	}
	auto result = MissedUnread{
		.counting = !forum->topicsList()->loaded(),
	};
	forum->enumerateTopics([&](not_null<Data::ForumTopic*> topic) {
		if (HasUnread(history, topic->rootId().bare)) {
			++result.topics;
			result.messages += topic->replies()->unreadCountCurrent();
		}
	});
	return result;
}

std::vector<MissedChat> UnreadChats(not_null<MissedState*> state) {
	auto result = std::vector<MissedChat>();
	auto pending = std::vector<Data::Forum*>();
	state->forbidden = {};
	const auto append = [&](not_null<Dialogs::MainList*> list) {
		for (const auto row : *list->indexed()) {
			const auto history = row->key().history();
			if (!history) {
				continue;
			} else if (!Allowed(history)) {
				if (!history->peer->isUser()
					&& OnlyCopyForbidden(history)
					&& history->chatListUnreadState().messages > 0) {
					++state->forbidden[int(Kind(history))];
				}
				continue;
			}
			const auto unread = CountUnread(history);
			if (const auto forum = history->peer->forum()) {
				if (state->forums[history] != forum) {
					state->forums[history] = forum;
					forum->chatsListChanges(
					) | rpl::on_next(state->refresh, state->box->lifetime());
				}
				if (unread.counting) {
					pending.push_back(forum);
				}
			}
			if (unread.messages
				|| (unread.counting && history->unreadCount() > 0)) {
				result.push_back({ history, unread });
			}
		}
	};
	const auto data = &state->session->data();
	append(data->chatsList());
	if (const auto archive = data->folderLoaded(Data::Folder::kId)) {
		append(archive->chatsList());
	}
	const auto late = !state->loading
		&& (QDateTime::currentDateTime() >= state->deadline);
	if (!pending.empty() && !late) {
		if (!ranges::contains(pending, state->loadingForum)) {
			state->loadingForum = pending.front();
		}
		state->loadingForum->requestTopics();
	}
	if (late) {
		for (auto &chat : result) {
			chat.unread.counting = false;
		}
	}
	state->waiting = state->loading || (!pending.empty() && !late);
	state->complete = state->complete && (pending.empty() || !late);
	std::stable_sort(result.begin(), result.end(), [](
			const MissedChat &a,
			const MissedChat &b) {
		return a.history->muted() < b.history->muted();
	});
	return result;
}

template <typename Callback>
void EnumerateRows(const MissedSection &section, Callback &&callback) {
	for (auto i = 0, count = section.list->fullRowsCount(); i != count; ++i) {
		callback(section.list->rowAt(i));
	}
}

[[nodiscard]] bool AllChecked(const std::vector<MissedSection> &sections) {
	auto shown = 0;
	auto checked = 0;
	for (const auto &section : sections) {
		EnumerateRows(section, [&](not_null<PeerListRow*> row) {
			if (!row->hidden()) {
				++shown;
				checked += row->checked() ? 1 : 0;
			}
		});
	}
	return shown && (shown == checked);
}

void UpdateTotals(not_null<MissedState*> state) {
	const auto name = [](bool all) {
		return all
			? Text("Deselect all", "Снять все")
			: Text("Select all", "Выбрать все");
	};
	auto chats = 0;
	auto messages = 0;
	for (const auto &section : state->sections) {
		EnumerateRows(section, [&](not_null<PeerListRow*> row) {
			if (row->checked()) {
				++chats;
				messages += state->unread[row->peer()].messages;
			}
		});
		section.all->setText(name(AllChecked({ section })));
	}
	state->all = name(AllChecked(state->sections));
	state->total->setText(MissedTotal(chats, messages, Ayu::UseRussian())
		+ '\n' + Disclosure(ActiveProvider()));
}

void ToggleAll(
		not_null<MissedState*> state,
		const std::vector<MissedSection> &sections) {
	const auto checked = !AllChecked(sections);
	auto rows = std::vector<std::pair<PeerListContent*, PeerListRow*>>();
	for (const auto &section : sections) {
		EnumerateRows(section, [&](not_null<PeerListRow*> row) {
			if (!row->hidden() && row->checked() != checked) {
				rows.emplace_back(section.list, row);
			}
		});
	}
	// More rows than the window can show, no need to animate each of them.
	const auto animated = (rows.size() > 20)
		? anim::type::instant
		: anim::type::normal;
	for (const auto &[list, row] : rows) {
		list->changeCheckState(row, checked, animated);
		list->updateRow(row);
	}
	state->touched = true;
	UpdateTotals(state);
}

void RefreshTabs(not_null<MissedState*> state) {
	auto counts = MissedCounts();
	for (const auto &section : state->sections) {
		counts[int(section.kind)] = section.list->fullRowsCount();
	}
	if (state->tab && !MissedChats(counts, state->tab)) {
		state->tab = std::nullopt;
	}
	auto tabs = MissedTabs(counts);
	if (state->shownTabs == tabs) {
		return;
	}
	auto buttons = std::vector<Ui::SubTabs::Tab>();
	for (const auto &tab : tabs) {
		buttons.push_back({
			.id = TabId(tab.kind),
			.text = tr::marked((tab.kind
				? SectionTitle(*tab.kind)
				: Text("All", "Все")) + ' ' + QString::number(tab.count)),
		});
	}
	state->shownTabs = std::move(tabs);
	state->tabs->entity()->setTabs(std::move(buttons));
	if (!state->shownTabs.empty()) {
		state->tabs->entity()->setActiveTab(TabId(state->tab));
	}
	state->tabs->toggle(!state->shownTabs.empty(), anim::type::instant);
}

// Hides what is not of the open tab or not searched for, a chat chosen
// before stays chosen.
void ApplySearch(not_null<MissedState*> state) {
	auto above = false;
	for (const auto &section : state->sections) {
		const auto closed = state->tab && (*state->tab != section.kind);
		auto shown = 0;
		EnumerateRows(section, [&](not_null<PeerListRow*> row) {
			const auto hidden = closed || !MissedMatches(
				state->query,
				row->generateNameWords());
			if (row->hidden() != hidden) {
				section.list->setRowHidden(row, hidden);
			}
			shown += hidden ? 0 : 1;
		});
		section.list->refreshRows();
		section.gap->toggle(shown && above, anim::type::instant);
		section.wrap->toggle(shown, anim::type::instant);
		section.header->toggle(!state->tab, anim::type::instant);
		above = above || shown;
	}
	state->status(state->waiting
		? Text("Loading chat list", "Загружаю список чатов")
		: !state->complete
		? Text("Some chats could not be loaded.", "Не удалось загрузить часть чатов.")
		: above
		? QString()
		: state->query.isEmpty()
		? Text("There are no unread chats.", "Нет непрочитанных чатов.")
		: Text("No chats found.", "Чаты не найдены."));
	state->note(MissedForbidden(
		MissedChats(state->forbidden, state->tab),
		Ayu::UseRussian()));
	UpdateTotals(state);
}

void RefreshChats(not_null<MissedState*> state) {
	const auto chats = UnreadChats(state);
	auto places = std::map<PeerData*, int>();
	auto unread = std::map<PeerData*, MissedUnread>();
	for (const auto &chat : chats) {
		places.emplace(chat.history->peer, int(places.size()));
		unread.emplace(chat.history->peer, chat.unread);
	}
	for (const auto &section : state->sections) {
		for (auto i = section.list->fullRowsCount(); i != 0; --i) {
			const auto row = section.list->rowAt(i - 1);
			if (!unread.contains(row->peer())) {
				section.list->removeRow(row);
			}
		}
	}
	for (const auto &chat : chats) {
		const auto peer = chat.history->peer;
		const auto section = ranges::find(
			state->sections,
			Kind(chat.history),
			&MissedSection::kind);
		auto row = section->list->findRow(peer->id.value);
		const auto fresh = !row;
		if (fresh) {
			auto created = std::make_unique<PeerListRow>(peer);
			row = created.get();
			section->list->appendRow(std::move(created));
		}
		if (fresh || state->unread[peer] != chat.unread) {
			row->setCustomStatus(MissedStatus(chat.unread, Ayu::UseRussian()));
			if (!fresh) {
				section->list->updateRow(row);
			}
		}
	}
	state->unread = std::move(unread);

	// Rows keep their places as soon as the person starts choosing.
	if (!state->touched && !state->box->scrollTop()) {
		for (const auto &section : state->sections) {
			section.list->reorderRows([&](auto begin, auto end) {
				std::stable_sort(begin, end, [&](const auto &a, const auto &b) {
					return places[a->peer()] < places[b->peer()];
				});
			});
		}
	}
	RefreshTabs(state);
	ApplySearch(state);
}

void AddSection(
		not_null<MissedState*> state,
		not_null<Ui::VerticalLayout*> rows,
		std::shared_ptr<Main::SessionShow> show,
		MissedKind kind) {
	auto section = MissedSection{ .kind = kind };
	section.gap = AddWide(rows, object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(
		rows,
		object_ptr<Ui::VerticalLayout>(rows)));
	AddGap(section.gap->entity());
	section.wrap = AddWide(rows, object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(
		rows,
		object_ptr<Ui::VerticalLayout>(rows)));
	const auto inner = section.wrap->entity();
	section.header = AddWide(inner, object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(
		inner,
		object_ptr<Ui::VerticalLayout>(inner)));
	const auto header = section.header->entity();
	AddHeader(header, SectionTitle(kind));
	section.all = Ui::CreateChild<Ui::LinkButton>(
		header,
		Text("Select all", "Выбрать все"));
	section.all->setObjectName(u"assistant-missed-all"_q);
	rpl::combine(
		header->sizeValue(),
		section.all->widthValue()
	) | rpl::on_next([=, all = section.all](QSize size, int) {
		all->moveToRight(
			st::hqAiParagraphPadding.right(),
			(size.height()
				- st::defaultSubsectionTitlePadding.bottom()
				- all->height()),
			size.width());
	}, section.all->lifetime());
	section.all->show();

	const auto delegate = inner->lifetime().make_state<
		PeerListContentDelegateShow>(std::move(show));
	const auto controller = inner->lifetime().make_state<MissedList>(
		state->session,
		[=] {
			state->touched = true;
			UpdateTotals(state);
		});
	controller->setStyleOverrides(&st::peerListSingleRow);
	section.list = inner->add(object_ptr<PeerListContent>(inner, controller));
	section.list->setObjectName(u"assistant-missed-list"_q);
	delegate->setContent(section.list);
	controller->setDelegate(delegate);

	section.all->setClickedCallback([=] {
		ToggleAll(state, { section });
	});
	section.gap->toggle(false, anim::type::instant);
	section.wrap->toggle(false, anim::type::instant);
	state->sections.push_back(section);
}

void FillMissed(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	const auto state = box->lifetime().make_state<MissedState>();
	const auto session = &controller->session();
	state->box = box;
	state->session = session;
	box->setTitle(rpl::single(Text("What I missed", "Что я пропустил")));
	box->setWidth(st::boxWideWidth);
	box->setMinHeight(st::boxMaxListHeight);
	box->setMaxHeight(st::boxMaxListHeight);
	const auto top = box->setPinnedToTopContent(
		object_ptr<Ui::VerticalLayout>(box));
	const auto search = top->add(object_ptr<Ui::MultiSelect>(
		top,
		st::defaultMultiSelect,
		tr::lng_participant_filter()));
	state->tabs = AddWide(top, object_ptr<Ui::SlideWrap<Ui::SubTabs>>(
		top,
		object_ptr<Ui::SubTabs>(top, st::defaultSubTabs)));
	state->tabs->entity()->setObjectName(u"assistant-missed-tabs"_q);
	state->tabs->toggle(false, anim::type::instant);
	top->resizeToWidth(st::boxWideWidth);
	state->tabs->entity()->activated() | rpl::on_next([=](const QString &id) {
		state->tab = (id == TabId(std::nullopt))
			? std::nullopt
			: std::make_optional(MissedKind(id.toInt()));
		state->tabs->entity()->setActiveTab(id);
		box->scrollToY(0);
		ApplySearch(state);
	}, state->tabs->lifetime());
	box->setFocusCallback([=] { search->setInnerFocus(); });
	search->setQueryChangedCallback([=](const QString &query) {
		state->query = TextUtilities::PrepareSearchWords(query);
		box->scrollToY(0);
		ApplySearch(state);
	});
	state->total = box->setPinnedToBottomContent(
		object_ptr<Ui::PaddingWrap<Ui::FlatLabel>>(
			box,
			object_ptr<Ui::FlatLabel>(box, QString(), st::hqAiCaption),
			st::hqAiParagraphPadding))->entity();
	state->total->setObjectName(u"assistant-missed-total"_q);
	const auto rows = AddRows(box);
	state->status = AddNotice(rows);
	for (const auto kind : {
		MissedKind::People,
		MissedKind::Groups,
		MissedKind::Channels,
		MissedKind::Bots,
	}) {
		AddSection(state, rows, controller->uiShow(), kind);
	}
	state->note = AddNotice(rows);
	box->addButton(rpl::single(Text("Recap", "Пересказать")), [=] {
		InvokeQueued(box, [=] {
			if (!Enabled() || SigningIn()) {
				box->closeBox();
				return;
			}
			auto chats = std::vector<History*>();
			for (const auto &section : state->sections) {
				EnumerateRows(section, [&](not_null<PeerListRow*> row) {
					const auto history = session->data().history(row->peer());
					if (row->checked() && Allowed(history)) {
						chats.push_back(history);
					}
				});
			}
			if (chats.empty()) {
				controller->showToast(Text(
					"Select at least one chat.",
					"Выберите хотя бы один чат."));
				return;
			}
			const auto window = controller;
			box->closeBox();
			RunMissed(window, std::move(chats));
		});
	});
	box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
	box->addLeftButton(state->all.value(), [=] {
		ToggleAll(state, state->sections);
	});
	state->refresh = [=] {
		if (!std::exchange(state->scheduled, true)) {
			QTimer::singleShot(kMissedRefresh, box, [=] {
				state->scheduled = false;
				RefreshChats(state);
			});
		}
	};
	AyuLock::Changes(session) | rpl::on_next(state->refresh, box->lifetime());
	session->data().chatsListChanges() | rpl::on_next(state->refresh, box->lifetime());
	session->changes().historyUpdates(Data::HistoryUpdate::Flag::UnreadView
	) | rpl::on_next(state->refresh, box->lifetime());
	session->changes().topicUpdates(Data::TopicUpdate::Flag::UnreadView
		| Data::TopicUpdate::Flag::Destroyed
	) | rpl::on_next(state->refresh, box->lifetime());
	session->changes().peerUpdates(Data::PeerUpdate::Flag::Rights
		| Data::PeerUpdate::Flag::Notifications
	) | rpl::on_next(state->refresh, box->lifetime());
	ProviderChanges() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
	Changes() | rpl::on_next([=] {
		if (!Enabled() || SigningIn()) {
			box->closeBox();
		}
	}, box->lifetime());
	RefreshChats(state);
	LoadChatList(box, session, [=](bool complete) {
		state->loading = false;
		state->complete = complete;
		state->deadline = QDateTime::currentDateTime().addMSecs(kMissedTopicsWait);
		QTimer::singleShot(kMissedTopicsWait, box, state->refresh);
		RefreshChats(state);
	});
}

class AttachmentsController final : public PeerListController {
public:
	explicit AttachmentsController(not_null<Main::Session*> session)
	: _session(session) {
	}

	Main::Session &session() const override {
		return *_session;
	}

	void prepare() override {
		delegate()->peerListSetTitle(rpl::single(Text(
			"Attach a chat", "Прикрепить чат")));
		delegate()->peerListSetAdditionalTitle(rpl::single(Text(
			"Up to 10 chats", "До 10 чатов")));
		delegate()->peerListSetSearchMode(PeerListSearchMode::Enabled);
		setSearchNoResultsText(Text("No chats found.", "Чаты не найдены."));
		refresh();
		for (const auto history : AssistantDialog(_session)->attachments()) {
			if (Allowed(history)) {
				if (const auto row = delegate()->peerListFindRow(
						history->peer->id.value)) {
					delegate()->peerListSetRowChecked(row, true);
				}
			}
		}
		updateLimit();
		_session->data().chatsListChanges(
		) | rpl::on_next([=] {
			refresh();
		}, lifetime());
		_session->data().contactsLoaded().value(
		) | rpl::on_next([=] {
			refresh();
		}, lifetime());
		_session->changes().peerUpdates(
			Data::PeerUpdate::Flag::Rights
		) | rpl::on_next([=] {
			refresh();
		}, lifetime());
		AyuLock::Changes(_session) | rpl::on_next([=] {
			refresh();
		}, lifetime());
	}

	void rowClicked(not_null<PeerListRow*> row) override {
		const auto history = _session->data().history(row->peer());
		if (Allowed(history)
			&& (row->checked()
				|| delegate()->peerListSelectedRowsCount() < 10)) {
			delegate()->peerListSetRowChecked(row, !row->checked());
			updateLimit();
		}
	}

	void itemDeselectedHook(not_null<PeerData*> peer) override {
		updateLimit();
	}

	void load(QObject *context) {
		_loading = true;
		refresh();
		LoadChatList(context, _session, [=](bool) {
			_loading = false;
			refresh();
		});
	}

private:
	void refresh() {
		for (auto i = delegate()->peerListFullRowsCount(); i != 0; --i) {
			const auto row = delegate()->peerListRowAt(i - 1);
			if (!Allowed(_session->data().history(row->peer()))) {
				if (row->checked()) {
					delegate()->peerListSetRowChecked(row, false);
				}
				delegate()->peerListRemoveRow(row);
			}
		}
		const auto append = [&](History *history) {
			if (Allowed(history)
				&& !delegate()->peerListFindRow(history->peer->id.value)) {
				delegate()->peerListAppendRow(
					std::make_unique<PeerListRow>(history->peer));
			}
		};
		const auto appendList = [&](not_null<Dialogs::IndexedList*> list) {
			for (const auto row : *list) {
				append(row->key().history());
			}
		};
		for (const auto history : AssistantDialog(_session)->attachments()) {
			append(history);
		}
		appendList(_session->data().chatsList()->indexed());
		if (const auto archive = _session->data().folderLoaded(Data::Folder::kId)) {
			appendList(archive->chatsList()->indexed());
		}
		appendList(_session->data().contactsNoChatsList());
		setDescription(object_ptr<Ui::FlatLabel>(nullptr,
			_loading ? Text("Loading chat list", "Загружаю список чатов")
			: delegate()->peerListFullRowsCount() ? QString()
			: Text("No chats found.", "Чаты не найдены."), st::hqAiSubText));
		updateLimit();
	}

	void updateLimit() {
		const auto full = (delegate()->peerListSelectedRowsCount() >= 10);
		for (auto i = 0; i != delegate()->peerListFullRowsCount(); ++i) {
			const auto row = delegate()->peerListRowAt(i);
			row->setDisabledState((full && !row->checked())
				? PeerListRow::State::Disabled
				: PeerListRow::State::Active);
		}
		delegate()->peerListRefreshRows();
	}

	const not_null<Main::Session*> _session;
	bool _loading = false;

};

class PermissionRow final : public PeerListRowWithLink {
public:
	explicit PermissionRow(not_null<PeerData*> peer)
	: PeerListRowWithLink(peer) {
		setActionLink(Text("Remove", "Убрать"));
		setCustomStatus(Text(
			"Always for this chat", "Всегда для этого чата"));
	}

	QString generateName() override {
		const auto name = peer()->name();
		return name.isEmpty()
			? Text("Unavailable chat", "Недоступный чат")
			: name;
	}

};

class PermissionsController final : public PeerListController {
public:
	explicit PermissionsController(not_null<Main::Session*> session)
	: _session(session) {
	}

	Main::Session &session() const override {
		return *_session;
	}

	void prepare() override {
		delegate()->peerListSetTitle(rpl::single(Text(
			"Permissions", "Разрешения")));
		delegate()->peerListSetSearchMode(PeerListSearchMode::Enabled);
		setSearchNoResultsText(Text("No chats found.", "Чаты не найдены."));
		const auto dialog = AssistantDialog(_session);
		auto above = object_ptr<Ui::VerticalLayout>((QWidget*)nullptr);
		const auto add = [&](QString name, QString text, Fn<bool()> value, Fn<void(bool)> change) {
			const auto toggle = above->add(object_ptr<Ui::SettingsButton>(above,
				rpl::single(std::move(text)), st::settingsButtonNoIcon), QMargins(), style::al_justify);
			toggle->setObjectName(std::move(name));
			toggle->setAllowTextLines(0);
			toggle->toggleOn(rpl::single(value()) | rpl::then(
				dialog->changed() | rpl::map(value) | rpl::distinct_until_changed()));
			toggle->setClickedCallback([=] {
				InvokeQueued(toggle, [=] {
					if (toggle->toggled() != value()) {
						change(toggle->toggled());
					}
				});
			});
		};
		add(u"assistant-all-chats-toggle"_q,
			Text("Access to all chats", "Доступ ко всем чатам"),
			[=] { return dialog->allChats(); },
			[=](bool enabled) { dialog->setAllChats(enabled); });
		AddNote(above.data(),
			Text("The assistant looks through any chats without asking, their messages are sent to %1. Secret chats, locked chats and chats that forbid copying stay closed.",
				"Помощник смотрит любые чаты без вопросов, сообщения из них уходят в %1. Секретные чаты, чаты под замком и чаты с запретом копирования остаются закрыты.")
				.arg(Recipient(ActiveProvider())));
		add(u"assistant-public-channels-toggle"_q,
			Text("Always for public channels", "Всегда для открытых каналов"),
			[=] { return dialog->publicChannels(); },
			[=](bool enabled) { dialog->setPublicChannels(enabled); });
		AddNote(above.data(),
			Text("Public channels you follow and public posts in News. Groups and private channels still ask.",
				"Открытые каналы из подписок и вкладки «Новости». Для групп и закрытых каналов спрошу отдельно."));
		add(u"assistant-news-toggle"_q,
			Text("Read the News tab", "Читать вкладку «Новости»"),
			[=] { return dialog->newsAllowed(); },
			[=](bool enabled) { dialog->setNewsAllowed(enabled); });
		add(u"assistant-news-private-toggle"_q,
			Text("Private channels in News too", "И закрытые каналы из «Новостей»"),
			[=] { return dialog->newsPrivate().value_or(false); },
			[=](bool enabled) {
				dialog->setNewsPrivate(enabled ? std::make_optional(true) : std::nullopt);
			});
		AddNote(above.data(),
			Text("Private channels you follow. Until you decide, I will ask in the conversation.",
				"Закрытые каналы из ваших подписок. Пока вы не решили, спрошу в разговоре."));
		delegate()->peerListSetAboveWidget(std::move(above));
		refresh();
		AyuLock::Changes(_session) | rpl::on_next([=] {
			refresh();
		}, lifetime());
	}

	void refresh() {
		auto allowed = Permissions(_session->uniqueId());
		std::erase_if(allowed, [&](quint64 id) {
			return !Allowed(_session->data().history(PeerId(id)));
		});
		for (auto i = delegate()->peerListFullRowsCount(); i != 0; --i) {
			const auto row = delegate()->peerListRowAt(i - 1);
			if (!ranges::contains(allowed, row->id())) {
				delegate()->peerListRemoveRow(row);
			}
		}
		for (const auto id : allowed) {
			if (!delegate()->peerListFindRow(id)) {
				delegate()->peerListAppendRow(std::make_unique<PermissionRow>(
					_session->data().peer(PeerId(id))));
			}
		}
		auto text = tr::marked(allowed.empty()
			? Text("No permanently allowed chats.",
				"Нет постоянно разрешённых чатов.")
			: QString());
		const auto dialog = AssistantDialog(_session);
		auto changes = QStringList();
		for (const auto &change : { u"mark_read"_q, u"archive"_q, u"unarchive"_q,
				u"mute"_q, u"unmute"_q, u"pin"_q, u"unpin"_q, u"mark_unread"_q }) {
			if (!dialog->automatic(change)) {
				continue;
			}
			const auto name = change == u"mark_read"_q
				? Text("Mark read", "Отметить прочитанным")
				: change == u"mark_unread"_q ? Text("Mark unread", "Отметить непрочитанным")
				: change == u"pin"_q ? Text("Pin", "Закрепить")
				: change == u"unpin"_q ? Text("Unpin", "Открепить")
				: change == u"archive"_q ? Text("Archive", "Убрать в архив")
				: change == u"unarchive"_q ? Text("Unarchive", "Вернуть из архива")
				: change == u"mute"_q ? Text("Mute", "Выключить звук")
				: Text("Unmute", "Включить звук");
			changes.push_back(change);
			if (!text.empty()) {
				text.append('\n');
			}
			text.append(tr::marked(name + u" · "_q));
			text.append(tr::link(Text("Ask again", "Снова спрашивать"), int(changes.size())));
		}
		auto description = object_ptr<Ui::FlatLabel>(nullptr,
			rpl::single(std::move(text)), st::hqAiSubText);
		const auto raw = description.data();
		for (auto i = 0; i != changes.size(); ++i) {
			raw->setLink(i + 1, std::make_shared<LambdaClickHandler>([=, this] {
				InvokeQueued(raw, [=, this] {
					dialog->revokeAutomatic(changes[i]);
					refresh();
				});
			}));
		}
		setDescription(std::move(description));
		sortByName();
		delegate()->peerListRefreshRows();
	}

	void setRemoveCallback(Fn<void(quint64)> remove) {
		_remove = std::move(remove);
	}

	void rowClicked(not_null<PeerListRow*> row) override {
	}

	void rowRightActionClicked(not_null<PeerListRow*> row) override {
		if (const auto remove = _remove) {
			remove(row->id());
		}
	}

private:
	const not_null<Main::Session*> _session;
	Fn<void(quint64)> _remove;

};

} // namespace

void ShowMissed(not_null<Window::SessionController*> controller) {
	if (Enabled() && !SigningIn()) {
		controller->show(Box<Ui::GenericBox>(FillMissed, controller));
	}
}

void ShowAttachments(not_null<Window::SessionController*> controller) {
	if (!Enabled() || SigningIn()) {
		return;
	}
	const auto session = &controller->session();
	auto list = std::make_unique<AttachmentsController>(session);
	const auto raw = list.get();
	controller->show(Box<PeerListBox>(
		std::move(list),
		[=](not_null<PeerListBox*> box) {
			raw->load(box);
			box->addButton(rpl::single(Text("Done", "Готово")), [=] {
				InvokeQueued(box, [=] {
					if (!Enabled() || SigningIn()) {
						box->closeBox();
						return;
					}
					const auto peers = box->collectSelectedRows();
					auto selected = std::vector<History*>();
					for (const auto peer : peers) {
						const auto history = session->data().history(peer);
						if (Allowed(history) && selected.size() < 10) {
							selected.push_back(history);
						}
					}
					const auto dialog = AssistantDialog(session);
					const auto attached = dialog->attachments();
					box->closeBox();
					for (const auto history : attached) {
						if (!ranges::contains(selected, history)) {
							dialog->detach(history);
						}
					}
					for (const auto history : selected) {
						dialog->attach(history);
					}
				});
			});
			box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] {
				box->closeBox();
			});
			ProviderChanges() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
			Changes() | rpl::on_next([=] {
				if (!Enabled() || SigningIn()) {
					box->closeBox();
				}
			}, box->lifetime());
		}));
}

void ShowPermissions(not_null<Window::SessionController*> controller) {
	if (!Enabled() || SigningIn()) {
		return;
	}
	const auto session = &controller->session();
	auto list = std::make_unique<PermissionsController>(session);
	const auto raw = list.get();
	controller->show(Box<PeerListBox>(
		std::move(list),
		[=](not_null<PeerListBox*> box) {
			const auto weak = QPointer<PeerListBox>(box.get());
			raw->setRemoveCallback([=](quint64 peerId) {
				InvokeQueued(box, [=] {
					const auto saved = Revoke(session->uniqueId(), peerId);
					if (weak) {
						raw->refresh();
					}
					if (!saved) {
						controller->showToast(Text(
							"Could not save permissions. Try again.",
							"Не удалось сохранить разрешения. Повторите попытку."));
					}
				});
			});
			box->addButton(rpl::single(Text("Remove all", "Убрать все")), [=] {
				InvokeQueued(box, [=] {
					const auto saved = RevokeAll(session->uniqueId());
					const auto dialog = AssistantDialog(session);
					dialog->setPublicChannels(false);
					dialog->setAllChats(false);
					for (const auto &change : { u"mark_read"_q, u"archive"_q,
						u"unarchive"_q, u"mute"_q, u"unmute"_q, u"pin"_q, u"unpin"_q, u"mark_unread"_q }) {
						dialog->revokeAutomatic(change);
					}
					if (weak) {
						raw->refresh();
					}
					if (!saved) {
						controller->showToast(Text(
							"Could not save permissions. Try again.",
							"Не удалось сохранить разрешения. Повторите попытку."));
					}
				});
			});
			box->addButton(rpl::single(Text("Close", "Закрыть")), [=] {
				box->closeBox();
			});
			ProviderChanges() | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
			Changes() | rpl::on_next([=] {
				if (!Enabled() || SigningIn()) {
					box->closeBox();
				}
			}, box->lifetime());
		}));
}

} // namespace HqAi
