#include "ayu/ui/hq_ghost_ui.h"

#include "ayu/hq_ghost.h"
#include "ayu/hq_ghost_lang.h"
#include "boxes/peer_list_controllers.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "data/data_thread.h"
#include "history/history.h"
#include "main/main_session.h"
#include "settings/settings_common.h"
#include "ui/boxes/single_choice_box.h"
#include "ui/layers/generic_box.h"
#include "ui/painter.h"
#include "ui/vertical_list.h"
#include "ui/widgets/buttons.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_icons.h"
#include "styles/style_info.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"

namespace AyuGhost {
namespace {

QString Label(Rule rule) {
	return Text((rule == Rule::Enabled)
		? Phrase::Enabled
		: (rule == Rule::Disabled)
		? Phrase::Disabled
		: Phrase::Default);
}

QString Summary(ChatRules rules) {
	return (rules.read == rules.typing && rules.read == rules.stories)
		? Label(rules.read)
		: Text(Phrase::Separate);
}

void ChooseRule(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer,
		Rule ChatRules::*member) {
	const auto rules = Get(peer);
	const auto initial = member
		? int(rules.*member)
		: (rules.read == rules.typing && rules.read == rules.stories)
		? int(rules.read)
		: -1;
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		const auto options = std::vector<QString>{
			Label(Rule::Default),
			Label(Rule::Enabled),
			Label(Rule::Disabled),
		};
		SingleChoiceBox(box, {
			.title = rpl::single(Text(Phrase::Here)),
			.options = options,
			.initialSelection = initial,
			.callback = [=](int index) {
				auto rules = Get(peer);
				const auto rule = Rule(index);
				if (member) {
					rules.*member = rule;
				} else {
					rules = { rule, rule, rule };
				}
				Set(peer, rules);
			},
		});
	}), Ui::LayerOption::KeepOther);
}

class RuleRow final : public PeerListRow {
public:
	using PeerListRow::PeerListRow;

	QString generateName() override {
		const auto name = PeerListRow::generateName();
		return name.isEmpty() ? QString::number(peer()->id.value) : name;
	}

};

class ChatPicker final : public ChatsListBoxController {
public:
	ChatPicker(
		not_null<Main::Session*> session,
		Fn<void(not_null<PeerData*>)> chosen)
	: ChatsListBoxController(session)
	, _session(session)
	, _chosen(std::move(chosen)) {
	}

	Main::Session &session() const override {
		return *_session;
	}

	void rowClicked(not_null<PeerListRow*> row) override {
		auto chosen = _chosen;
		chosen(row->peer());
	}

protected:
	void prepareViewHook() override {
		delegate()->peerListSetTitle(rpl::single(Text(Phrase::Add)));
	}

	std::unique_ptr<Row> createRow(not_null<History*> history) override {
		return history->peer->isSecretChat() ? nullptr : std::make_unique<Row>(history);
	}

private:
	const not_null<Main::Session*> _session;
	Fn<void(not_null<PeerData*>)> _chosen;

};

class ChatsController final : public PeerListController {
public:
	explicit ChatsController(not_null<Window::SessionController*> controller)
	: _controller(controller) {
	}

	Main::Session &session() const override {
		return _controller->session();
	}

	void prepare() override {
		delegate()->peerListSetTitle(rpl::single(Text(Phrase::Chats)));
		setDescriptionText(Text(Phrase::Network));
		rpl::single(rpl::empty) | rpl::then(
			Changes(&session())
		) | rpl::on_next([=] {
			refresh();
		}, lifetime());
	}

	void rowClicked(not_null<PeerListRow*> row) override {
		ShowChatSettings(_controller, row->peer());
	}

private:
	void refresh() {
		for (const auto id : _visible) {
			if (const auto row = delegate()->peerListFindRow(id)) {
				delegate()->peerListRemoveRow(row);
			}
		}
		_visible.clear();
		for (const auto &[id, rules] : List(&session())) {
			const auto peer = session().data().peer(PeerId(id));
			auto row = std::make_unique<RuleRow>(peer);
			row->setCustomStatus(Summary(rules), false);
			_visible.push_back(row->id());
			delegate()->peerListAppendRow(std::move(row));
		}
		delegate()->peerListRefreshRows();
	}

	const not_null<Window::SessionController*> _controller;
	std::vector<PeerListRowId> _visible;

};

void ChooseChat(not_null<Window::SessionController*> controller) {
	const auto weak = std::make_shared<base::weak_qptr<Ui::BoxContent>>();
	*weak = controller->show(Box<PeerListBox>(
		std::make_unique<ChatPicker>(
			&controller->session(),
			[=](not_null<PeerData*> peer) {
				if (*weak) {
					(*weak)->closeBox();
				}
				ShowChatSettings(controller, peer);
			}),
		[](not_null<PeerListBox*> box) {
			box->addButton(rpl::single(Text(Phrase::Cancel)), [=] { box->closeBox(); });
		}), Ui::LayerOption::KeepOther);
}

} // namespace

void ShowChatSettings(
		not_null<Window::SessionController*> controller,
		not_null<PeerData*> peer) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text(Phrase::Here)));
		const auto layout = box->verticalLayout();
		Ui::AddDividerText(layout, rpl::single(peer->name()));
		const auto add = [&](Phrase phrase, Rule ChatRules::*member) {
			auto label = rpl::single(rpl::empty) | rpl::then(
				Changes(&peer->session())
			) | rpl::map([=] {
				const auto rules = Get(peer);
				return member ? Label(rules.*member) : Summary(rules);
			});
			Settings::AddButtonWithLabel(
				layout,
				rpl::single(Text(phrase)),
				std::move(label),
				st::settingsButton
			)->setClickedCallback([=] {
				ChooseRule(controller, peer, member);
			});
		};
		add(Phrase::Here, nullptr);
		add(Phrase::Read, &ChatRules::read);
		add(Phrase::Typing, &ChatRules::typing);
		add(Phrase::Stories, &ChatRules::stories);
		Ui::AddDividerText(layout, rpl::single(Text(Phrase::Network)));
		Settings::AddButtonWithIcon(
			layout,
			rpl::single(Text(Phrase::Remove)),
			st::settingsButton,
			{ .icon = &st::menuIconDelete }
		)->setClickedCallback([=] {
			Set(peer, {});
			box->closeBox();
		});
		box->addButton(rpl::single(Text(Phrase::Close)), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void SetupProfileButton(
		not_null<Ui::SettingsButton*> button,
		not_null<PeerData*> peer) {
	const auto icon = Ui::CreateChild<Ui::RpWidget>(button.get());
	const auto active = icon->lifetime().make_state<bool>(false);
	icon->setAttribute(Qt::WA_TransparentForMouseEvents);
	icon->setGeometry(
		QRect(st::infoSharedMediaButtonIconPosition, st::ayuGhostIcon.size()));
	icon->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(icon);
		const auto &image = *active ? st::ayuGhostActiveIcon : st::ayuGhostIcon;
		image.paint(p, 0, 0, icon->width());
	}, icon->lifetime());
	StatusValue(peer) | rpl::on_next([=](Status status) {
		*active = (status != Status::Off);
		icon->update();
	}, icon->lifetime());
	icon->show();

	Settings::CreateRightLabel(
		button,
		StatusValue(peer) | rpl::map([](Status status) {
			return Text((status == Status::On)
				? Phrase::StatusOn
				: (status == Status::Off)
				? Phrase::StatusOff
				: Phrase::StatusPartial);
		}),
		st::infoSharedMediaButton,
		rpl::single(Text(Phrase::Here)));
}

void ShowChats(not_null<Window::SessionController*> controller) {
	controller->show(Box<PeerListBox>(
		std::make_unique<ChatsController>(controller),
		[=](not_null<PeerListBox*> box) {
			box->addButton(rpl::single(Text(Phrase::Add)), [=] {
				ChooseChat(controller);
			});
			box->addButton(rpl::single(Text(Phrase::Close)), [=] { box->closeBox(); });
		}));
}

} // namespace AyuGhost
