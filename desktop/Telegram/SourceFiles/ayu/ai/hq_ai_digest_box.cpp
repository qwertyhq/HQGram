#include "ayu/ai/hq_ai_digest.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_chat_list.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_text.h"
#include "ayu/hq_lock.h"
#include "base/invoke_queued.h"
#include "boxes/peer_list_controllers.h"
#include "crl/crl_on_main.h"
#include "data/data_chat_filters.h"
#include "data/data_changes.h"
#include "data/data_peer.h"
#include "data/data_session.h"
#include "history/history.h"
#include "main/main_session.h"
#include "ui/effects/ripple_animation.h"
#include "ui/layers/generic_box.h"
#include "ui/painter.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/time_input.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_choose_date_time.h"
#include "styles/style_layers.h"
#include "styles/style_menu_icons.h"
#include "styles/style_passcode_box.h"

#include <QtCore/QPointer>
#include <QtCore/QTime>

#include <algorithm>
#include <array>

namespace HqAi {
namespace {

// Seven round buttons instead of a column of checkboxes.
class DayButton final : public Ui::RippleButton {
public:
	DayButton(QWidget *parent, QString text, QString name, bool checked)
	: RippleButton(parent, st::defaultRippleAnimation)
	, _text(std::move(text))
	, _checked(checked) {
		resize(st::hqAiDaySize, st::hqAiDaySize);
		setAccessibleName(name);
		setClickedCallback([=] { _checked = !_checked.current(); });
		_checked.changes() | rpl::on_next([=] { update(); }, lifetime());
	}

	[[nodiscard]] bool checked() const {
		return _checked.current();
	}
	[[nodiscard]] rpl::producer<bool> checkedChanges() const {
		return _checked.changes();
	}
	QAccessible::Role accessibilityRole() override {
		return QAccessible::Role::CheckBox;
	}
	Ui::AccessibilityState accessibilityState() const override {
		return { .checkable = true, .checked = _checked.current() };
	}

protected:
	void paintEvent(QPaintEvent *e) override {
		auto p = QPainter(this);
		auto hq = PainterHighQualityEnabler(p);
		p.setPen(Qt::NoPen);
		p.setBrush(checked() ? st::windowBgActive : st::windowBgOver);
		p.drawEllipse(rect());
		paintRipple(p, 0, 0);
		p.setFont(st::semiboldFont);
		p.setPen(checked() ? st::windowFgActive : st::windowSubTextFg);
		p.drawText(rect(), _text, style::al_center);
	}
	QImage prepareRippleMask() const override {
		return Ui::RippleAnimation::EllipseMask(size());
	}

private:
	const QString _text;
	rpl::variable<bool> _checked;

};

class DigestChatsController final : public ChatsListBoxController {
public:
	DigestChatsController(Main::Session *session, std::vector<History*> selected);
	Main::Session &session() const override;
	void rowClicked(not_null<PeerListRow*> row) override;

private:
	void prepareViewHook() override;
	std::unique_ptr<Row> createRow(not_null<History*> history) override;

	Main::Session *const _session;
	const std::vector<History*> _selected;

};

DigestChatsController::DigestChatsController(
		Main::Session *session,
		std::vector<History*> selected)
: ChatsListBoxController(session)
, _session(session)
, _selected(std::move(selected)) {
}

Main::Session &DigestChatsController::session() const {
	return *_session;
}

void DigestChatsController::prepareViewHook() {
	delegate()->peerListSetTitle(rpl::single(Text("Choose chats", "Выберите чаты")));
	delegate()->peerListSetAdditionalTitle(rpl::single(Text("Up to 50 chats", "До 50 чатов")));
	for (const auto history : _selected) {
		if (auto row = createRow(history)) {
			const auto raw = row.get();
			delegate()->peerListAppendRow(std::move(row));
			delegate()->peerListSetRowChecked(raw, true);
		}
	}
}

auto DigestChatsController::createRow(not_null<History*> history)
-> std::unique_ptr<Row> {
	return Allowed(history) && history->inChatList() ? std::make_unique<Row>(history) : nullptr;
}

void DigestChatsController::rowClicked(not_null<PeerListRow*> row) {
	if (Allowed(_session->data().history(row->peer()))
		&& (row->checked() || delegate()->peerListSelectedRowsCount() < 50)) {
		delegate()->peerListSetRowChecked(row, !row->checked());
	}
}

void ShowChatPicker(
		not_null<Window::SessionController*> controller,
		std::vector<History*> selected,
		Fn<void(std::vector<History*>)> done) {
	const auto session = &controller->session();
	controller->show(Box<PeerListBox>(
		std::make_unique<DigestChatsController>(session, std::move(selected)),
		[=](not_null<PeerListBox*> box) {
			LoadChatList(box, session, [](bool) {});
			box->addButton(rpl::single(Text("Done", "Готово")), [=] {
				InvokeQueued(box, [=] {
					auto result = std::vector<History*>();
					for (const auto peer : box->collectSelectedRows()) {
						const auto history = session->data().history(peer);
						if (Allowed(history) && result.size() < 50) {
							result.push_back(history);
						}
					}
					if (result.empty()) {
						controller->showToast(Text("Choose at least one chat.", "Выберите хотя бы один чат."));
						return;
					}
					const auto callback = done;
					box->closeBox();
					callback(std::move(result));
				});
			});
			box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
			AyuLock::Changes(session) | rpl::on_next([=] { box->closeBox(); }, box->lifetime());
			session->changes().peerUpdates(Data::PeerUpdate::Flag::Rights)
				| rpl::on_next([=] { box->closeBox(); }, box->lifetime());
			Changes() | rpl::on_next([=] {
				if (!Enabled() || SigningIn()) {
					box->closeBox();
				}
			}, box->lifetime());
		}));
}

struct DigestList {
	Ui::VerticalLayout *rows = nullptr;
	bool running = false;
};

struct DigestEditor {
	ActionCard original;
	ToolLabels labels;
	Ui::InputField *name = nullptr;
	Ui::FlatLabel *source = nullptr;
	Ui::FlatLabel *consent = nullptr;
	Fn<void(QString)> error;
	Ui::InputField *focus = nullptr;
	Ui::TimeInput *time = nullptr;
	Ui::SettingsButton *future = nullptr;
	std::vector<std::pair<QString, DayButton*>> days;
	bool ready = false;
	bool running = false;
};

const auto kDays = std::array{
	"mon", "tue", "wed", "thu", "fri", "sat", "sun",
};

QString DayName(int index) {
	const auto names = Ayu::UseRussian()
		? std::array{ "Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье" }
		: std::array{ "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday" };
	return QString::fromUtf8(names[index]);
}

QString ShortDayName(int index) {
	const auto names = Ayu::UseRussian()
		? std::array{ "Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс" }
		: std::array{ "Mo", "Tu", "We", "Th", "Fr", "Sa", "Su" };
	return QString::fromUtf8(names[index]);
}

QString FolderName(Main::Session *session, int folderId) {
	for (const auto &folder : session->data().chatsFilters().list()) {
		if (folder.id() == folderId && folderId > 0) {
			return folder.titleText().text;
		}
	}
	return {};
}

QJsonObject FolderDigest(Main::Session *session, int folderId) {
	for (const auto &value : DigestData(session->uniqueId())) {
		const auto config = value.toObject();
		if (config["source"].toString(u"folder"_q) == u"folder"_q
			&& config["folderId"].toInt() == folderId) {
			return config;
		}
	}
	return {};
}

QString ScheduleText(const QJsonObject &config) {
	auto days = QStringList();
	const auto chosen = config["days"].toArray();
	for (auto i = 0; i != kDays.size(); ++i) {
		if (chosen.contains(QString::fromLatin1(kDays[i]))) {
			days.push_back(ShortDayName(i));
		}
	}
	return (days.isEmpty() || days.size() == kDays.size()
		? Text("Every day", "Каждый день") : days.join(u", "_q))
		+ u" · "_q + config["time"].toString();
}

QString Source(const QJsonObject &config) {
	return config["source"].toString(u"folder"_q);
}

ToolLabels DigestLabels(Main::Session *session, const QJsonObject &config) {
	auto result = ToolLabels();
	if (Source(config) == u"chats"_q) {
		for (const auto &id : config["peers"].toArray()) {
			if (const auto history = session->data().historyLoaded(
					PeerId(id.toString().toULongLong()))) {
				if (Allowed(history) && history->inChatList()) {
					result.chats.push_back(history);
				}
			}
		}
	}
	return result;
}

QJsonObject Arguments(
		const QJsonObject &config,
		QString folder,
		QString change,
		const ToolLabels &labels) {
	const auto days = config["days"].toArray();
	const auto source = Source(config);
	auto chats = QJsonArray();
	for (auto i = 0; i != labels.chats.size(); ++i) {
		chats.append(u"c"_q + QString::number(i + 1));
	}
	auto result = QJsonObject{
		{ "change", change },
		{ "source", source },
		{ "name", config["name"].isString() ? config["name"] : QJsonValue() },
		{ "folder", source == u"folder"_q ? QJsonValue(folder) : QJsonValue() },
		{ "chats", source == u"chats"_q ? QJsonValue(chats) : QJsonValue() },
		{ "time", change == u"create"_q || change == u"edit"_q
			? (config["time"].isString() ? config["time"] : QJsonValue(u"20:00"_q)) : QJsonValue() },
		{ "days", days.isEmpty() ? QJsonValue() : QJsonValue(days) },
		{ "focus", config["focus"].toString() },
	};
	if (source == u"folder"_q) {
		result["future"] = config["future"].toBool(true);
	}
	if (change != u"create"_q && change != u"edit"_q
		&& !config["id"].toString().isEmpty()) {
		result["source"] = QJsonValue();
		result["folder"] = QJsonValue();
		result["chats"] = QJsonValue();
	}
	return result;
}

bool SameDigest(ActionCard a, ActionCard b) {
	a.snapshot.remove("config");
	b.snapshot.remove("config");
	return a.unchanged(b);
}

QString ChangedText() {
	return Text("Changed. Open the digest again.", "Изменилось. Откройте сводку ещё раз.");
}

void FillList(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<DigestList*> state);

QJsonObject EditorArguments(not_null<DigestEditor*> state) {
	auto args = state->original.args;
	args["focus"] = state->focus->getTextWithTags().text;
	if (state->name) {
		const auto name = state->name->getTextWithTags().text.trimmed();
		args["name"] = name.isEmpty() ? QJsonValue() : QJsonValue(name);
	}
	if (state->time) {
		args["time"] = QTime::fromString(state->time->valueCurrent(), u"H:mm"_q).toString(u"HH:mm"_q);
		auto days = QJsonArray();
		for (const auto &[name, checkbox] : state->days) {
			if (checkbox->checked()) {
				days.append(name);
			}
		}
		args["days"] = days.size() == kDays.size() ? QJsonValue() : QJsonValue(days);
	}
	if (state->future) {
		args["future"] = state->future->toggled();
	}
	return args;
}

bool HasDay(not_null<DigestEditor*> state) {
	return !state->time || std::any_of(state->days.begin(), state->days.end(), [](const auto &day) {
		return day.second->checked();
	});
}

// The source stands out, the conditions under it are quiet.
void ShowConsent(not_null<DigestEditor*> state, const ActionCard &card) {
	const auto lines = (card.snapshot["source"].toString() == u"chats"_q) ? 2 : 1;
	state->source->setText(card.detail.section('\n', 0, lines - 1));
	state->consent->setText(card.detail.section('\n', lines));
}

void RefreshConsent(
		not_null<Window::SessionController*> controller,
		not_null<DigestEditor*> state) {
	if (!state->ready || state->running) {
		return;
	}
	if (!HasDay(state)) {
		state->error(Text("Select at least one day.", "Выберите хотя бы один день."));
		return;
	}
	auto current = ActionCard();
	current.name = u"manage_digest"_q;
	current.args = EditorArguments(state);
	const auto error = PrepareDigest(&controller->session(), state->labels, current);
	if (!error.isEmpty()) {
		state->error(Text("Check the name, source and schedule.", "Проверьте название, источник и расписание."));
	} else if (!SameDigest(state->original, current)) {
		state->error(ChangedText());
	} else {
		ShowConsent(state, current);
		state->error({});
	}
}

void ShowEditor(
		not_null<Window::SessionController*> controller,
		int folderId,
		QJsonObject config,
		QString change,
		Fn<void()> updated) {
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Digest", "Сводка")));
		box->setWidth(st::boxWideWidth);
		const auto state = box->lifetime().make_state<DigestEditor>();
		state->original.name = u"manage_digest"_q;
		state->labels = DigestLabels(&controller->session(), config);
		state->original.args = Arguments(config, FolderName(&controller->session(), folderId), change, state->labels);
		const auto rows = AddRows(box);
		state->source = AddParagraph(rows, Source(config) == u"news"_q
			? Text("News tab", "Вкладка «Новости»")
			: Source(config) == u"chats"_q
			? Text("Selected chats", "Выбранные чаты")
			: Text("Folder “%1”", "Папка «%1»").arg(
				ToolMessageText(FolderName(&controller->session(), folderId))));
		state->consent = AddQuiet(rows,
			Text("Loading chat list", "Загружаю список чатов"));
		state->consent->setObjectName(u"assistant-digest-consent"_q);
		const auto scheduled = change != u"run_now"_q;
		const auto editSchedule = change == u"create"_q || change == u"edit"_q;
		if (change == u"create"_q) {
			AddGap(rows);
			AddHeader(rows, Text("Name", "Название"));
			state->name = rows->add(object_ptr<Ui::InputField>(rows,
				st::defaultInputField, rpl::single(Text("Short name", "Короткое название"))),
				st::hqAiFieldPadding, style::al_justify);
			state->name->setMaxLength(60);
			state->name->setText(config["name"].toString());
			state->name->setObjectName(u"assistant-digest-name"_q);
			state->name->changes() | rpl::on_next([=] {
				RefreshConsent(controller, state);
			}, state->name->lifetime());
		}
		if (Source(config) == u"chats"_q && editSchedule) {
			AddLine(rows, Text("Choose chats", "Выбрать чаты"), &st::menuIconChats, [=] {
				ShowChatPicker(controller, state->labels.chats, crl::guard(box, [=](std::vector<History*> chats) {
					if (state->running) {
						return;
					}
					auto labels = ToolLabels();
					labels.chats = std::move(chats);
					auto current = state->original;
					current.args = EditorArguments(state);
					auto selected = QJsonArray();
					for (auto i = 0; i != labels.chats.size(); ++i) {
						selected.append(u"c"_q + QString::number(i + 1));
					}
					current.args["chats"] = selected;
					const auto error = PrepareDigest(&controller->session(), labels, current);
					if (!error.isEmpty()
						|| (state->ready && current.snapshot["saved"] != state->original.snapshot["saved"])) {
						state->error(ChangedText());
						return;
					}
					state->ready = true;
					state->labels = std::move(labels);
					state->original = std::move(current);
					RefreshConsent(controller, state);
				}));
			});
		}
		if (editSchedule) {
			AddGap(rows);
			AddHeader(rows, Text("When", "Когда"));
			const auto clock = AddWide(rows, object_ptr<Ui::RpWidget>(rows),
				st::hqAiParagraphPadding);
			const auto label = Ui::CreateChild<Ui::FlatLabel>(clock,
				Text("Local time", "Местное время"), st::hqAiLineTitle);
			state->time = Ui::CreateChild<Ui::TimeInput>(clock,
				state->original.args["time"].toString(), st::scheduleTimeField,
				st::scheduleDateField, st::scheduleTimeSeparator, st::scheduleTimeSeparatorPadding);
			state->time->setObjectName(u"assistant-digest-time"_q);
			state->time->resizeToWidth(st::scheduleTimeWidth);
			clock->resize(clock->width(), state->time->height());
			clock->widthValue() | rpl::on_next([=, time = state->time](int width) {
				time->moveToRight(0, 0, width);
				label->moveToLeft(0, (time->height() - label->height()) / 2, width);
			}, label->lifetime());
			label->show();
			state->time->show();
			const auto week = AddWide(rows, object_ptr<Ui::RpWidget>(rows),
				st::hqAiDaysPadding);
			week->resize(week->width(), st::hqAiDaySize);
			const auto chosen = config["days"].toArray();
			for (auto i = 0; i != kDays.size(); ++i) {
				const auto day = QString::fromLatin1(kDays[i]);
				const auto button = Ui::CreateChild<DayButton>(week, ShortDayName(i),
					DayName(i), chosen.isEmpty() || chosen.contains(day));
				button->setObjectName(u"assistant-digest-"_q + day);
				button->show();
				state->days.emplace_back(day, button);
				button->checkedChanges() | rpl::on_next([=] { RefreshConsent(controller, state); }, button->lifetime());
			}
			week->widthValue() | rpl::on_next([=](int width) {
				const auto last = int(state->days.size()) - 1;
				for (auto i = 0; i <= last; ++i) {
					state->days[i].second->moveToLeft(
						(width - st::hqAiDaySize) * i / last, 0, width);
				}
			}, week->lifetime());
			state->time->value() | rpl::on_next([=] { RefreshConsent(controller, state); }, state->time->lifetime());
		}
		AddGap(rows);
		AddHeader(rows, Text("What should I look for?", "На что смотреть"));
		state->focus = rows->add(object_ptr<Ui::InputField>(rows,
			st::newGroupDescription, Ui::InputField::Mode::MultiLine,
			rpl::single(Text("For example, deadlines, money and questions to me",
				"Например, сроки, деньги и вопросы ко мне"))),
			st::hqAiFieldPadding, style::al_justify);
		state->focus->setMaxLength(500);
		state->focus->setMaxHeight(st::hqAiText.style.font->height * 4);
		state->focus->setText(config["focus"].toString());
		state->focus->setObjectName(u"assistant-digest-focus"_q);
		state->focus->changes() | rpl::on_next([=] { RefreshConsent(controller, state); }, state->focus->lifetime());
		if (scheduled && Source(config) == u"folder"_q) {
			state->future = AddSwitch(rows,
				Text("Also chats I add to the folder later", "И чаты, которые добавлю в папку позже"),
				nullptr, config["future"].toBool(true),
				[=](bool) { RefreshConsent(controller, state); });
			state->future->setObjectName(u"assistant-digest-future"_q);
		}
		state->error = AddNotice(rows);
		box->addButton(rpl::single(change == u"run_now"_q ? Text("Make now", "Сделать сейчас")
			: change == u"create"_q ? Text("Create", "Создать") : Text("Save", "Сохранить")), [=] {
			InvokeQueued(box, [=] {
				if (state->running || !state->ready || !Enabled() || SigningIn()) {
					return;
				}
				if (!HasDay(state)) {
					state->error(Text("Select at least one day.", "Выберите хотя бы один день."));
					return;
				}
				auto card = ActionCard();
				card.name = u"manage_digest"_q;
				card.args = EditorArguments(state);
				const auto error = PrepareDigest(&controller->session(), state->labels, card);
				if (!error.isEmpty() || !SameDigest(state->original, card)) {
					state->error(error.isEmpty() ? ChangedText()
						: Text("Could not prepare the digest. Check the source and schedule.",
							"Не удалось подготовить сводку. Проверьте источник и расписание."));
					return;
				}
				card.text = state->focus->getTextWithTags().text;
				state->running = true;
				card.state = ActionState::Running;
				SubmitAction(&controller->session(), std::move(card), crl::guard(box, [=](ActionResult result) {
					state->running = false;
					if (!result.success) {
						state->error(result.result.isEmpty()
							? Text("Could not save the digest. Try again.", "Не удалось сохранить сводку. Попробуйте ещё раз.")
							: result.result);
						return;
					}
					const auto callback = updated;
					box->closeBox();
					if (callback) {
						callback();
					}
				}));
			});
		});
		box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
		Changes() | rpl::on_next([=] {
			if (!Enabled() || SigningIn()) {
				box->closeBox();
			}
		}, box->lifetime());
		LoadChatList(box, &controller->session(), [=](bool) {
			if (!state->ready && Source(config) == u"chats"_q) {
				state->labels = DigestLabels(&controller->session(), config);
				state->original.args = Arguments(config, {}, change, state->labels);
			}
			if (change == u"create"_q && state->name && state->name->getTextWithTags().text.trimmed().isEmpty()) {
				auto name = Source(config) == u"news"_q ? Text("News", "Новости")
					: Source(config) == u"chats"_q ? Text("Selected chats", "Выбранные чаты")
					: FolderName(&controller->session(), folderId);
				const auto base = name.left(56);
				const auto data = DigestData(controller->session().uniqueId());
				for (auto i = 2; std::any_of(data.begin(), data.end(), [&](const auto &value) {
					return value.toObject()["name"].toString().compare(name, Qt::CaseInsensitive) == 0;
				}); ++i) {
					name = base + ' ' + QString::number(i);
				}
				state->name->setText(name.left(60));
			}
			state->original.args = EditorArguments(state);
			const auto error = PrepareDigest(&controller->session(), state->labels, state->original);
			if (!error.isEmpty()) {
				state->consent->setText(Text("The source is unavailable or the digest limit was reached.",
					"Источник недоступен или достигнут предел сводок."));
				return;
			}
			state->ready = true;
			ShowConsent(state, state->original);
			RefreshConsent(controller, state);
		});
	}));
}

void SubmitControl(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<DigestList*> state,
		QJsonObject config,
		QString change) {
	if (state->running || SigningIn()
		|| (!Enabled() && change != u"pause"_q && change != u"delete"_q)) {
		return;
	}
	auto card = ActionCard();
	card.name = u"manage_digest"_q;
	const auto currentName = FolderName(&controller->session(), config["folderId"].toInt());
	const auto labels = DigestLabels(&controller->session(), config);
	card.args = Arguments(config, currentName.isEmpty() ? config["name"].toString() : currentName, change, labels);
	const auto error = PrepareDigest(&controller->session(), labels, card);
	if (!error.isEmpty()) {
		controller->showToast(ChangedText());
		InvokeQueued(box, [=] { FillList(box, controller, state); });
		return;
	}
	state->running = true;
	state->rows->setEnabled(false);
	card.state = ActionState::Running;
	SubmitAction(&controller->session(), std::move(card), crl::guard(box, [=](ActionResult result) {
		state->running = false;
		state->rows->setEnabled(true);
		if (!result.success) {
			controller->showToast(result.result.isEmpty()
				? Text("Could not change the digest.", "Не удалось изменить сводку.") : result.result);
		}
		InvokeQueued(box, [=] { FillList(box, controller, state); });
	}));
}

void ShowFolders(not_null<Window::SessionController*> controller, Fn<void()> updated) {
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Choose a folder", "Выберите папку")));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		auto found = false;
		for (const auto &folder : controller->session().data().chatsFilters().list()) {
			if (folder.id() <= 0) {
				continue;
			}
			found = true;
			AddLine(rows, ToolMessageText(folder.titleText().text), &st::menuIconShowInFolder,
				[=, id = folder.id()] {
					const auto window = controller;
					const auto callback = updated;
					const auto config = FolderDigest(&window->session(), id);
					box->closeBox();
					ShowEditor(window, id, config,
						config.isEmpty() ? u"create"_q : u"edit"_q, callback);
				});
		}
		if (!found) {
			AddParagraph(rows, Text("There are no chat folders yet. Create one in Settings, Chat folders.",
				"Папок с чатами пока нет. Создайте папку в разделе «Настройки», «Папки с чатами»."));
		}
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
	}));
}

void ShowSources(not_null<Window::SessionController*> controller, Fn<void()> updated) {
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Digest source", "Источник сводки")));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		AddLine(rows, Text("Folder", "Папка"), &st::menuIconShowInFolder, [=] {
			const auto window = controller;
			const auto callback = updated;
			box->closeBox();
			ShowFolders(window, callback);
		});
		AddLine(rows, Text("Chosen chats", "Выбранные чаты"), &st::menuIconChats, [=] {
			const auto window = controller;
			const auto callback = updated;
			box->closeBox();
			ShowChatPicker(window, {}, [=](std::vector<History*> chats) {
				auto peers = QJsonArray();
				for (const auto history : chats) {
					peers.append(QString::number(history->peer->id.value));
				}
				ShowEditor(window, 0, {{"source", "chats"}, {"peers", peers}}, u"create"_q, callback);
			});
		});
		AddLine(rows, Text("News tab", "Вкладка «Новости»"), &st::menuIconNews, [=] {
			const auto window = controller;
			const auto callback = updated;
			box->closeBox();
			ShowEditor(window, 0, {{"source", "news"}}, u"create"_q, callback);
		});
		box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
	}));
}

void FillList(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<DigestList*> state) {
	state->rows->clear();
	const auto list = DigestData(controller->session().uniqueId());
	if (list.isEmpty()) {
		AddParagraph(state->rows, Text("The assistant reads a folder, chosen chats or the News tab on a schedule and sends you what matters.",
			"По расписанию помощник прочитает папку, выбранные чаты или вкладку «Новости» и пришлёт главное."));
	}
	const auto refresh = crl::guard(box, [=] {
		InvokeQueued(box, [=] { FillList(box, controller, state); });
	});
	for (const auto &value : list) {
		const auto config = value.toObject();
		const auto folderId = config["folderId"].toInt();
		const auto row = AddWide(state->rows, object_ptr<Ui::VerticalLayout>(state->rows));
		row->setObjectName(u"assistant-digest-"_q + config["id"].toString());
		const auto source = Source(config);
		const auto currentName = source == u"folder"_q
			? FolderName(&controller->session(), folderId) : QString();
		AddSwitch(row, ToolMessageText(config["name"].toString(currentName)),
			source == u"folder"_q ? &st::menuIconShowInFolder
				: source == u"news"_q ? &st::menuIconNews : &st::menuIconChats, config["enabled"].toBool(), [=](bool enabled) {
				if (enabled && !Enabled()) {
					controller->showToast(Text("Enable the assistant first.", "Сначала включите помощника."));
					refresh();
				} else if (enabled && config["provider"].toString() != ActiveProvider().id) {
					ShowEditor(controller, folderId, config, u"resume"_q, refresh);
					refresh();
				} else {
					SubmitControl(box, controller, state, config, enabled ? u"resume"_q : u"pause"_q);
				}
			})->setObjectName(u"assistant-digest-enabled"_q);
		if (source == u"folder"_q) {
			AddDetail(row, currentName.isEmpty()
				? Text("The folder was deleted or replaced. Digest paused.",
					"Папка удалена или заменена. Сводка приостановлена.")
				: Text("Folder “%1”", "Папка «%1»").arg(ToolMessageText(currentName)));
		} else if (source == u"chats"_q) {
			AddDetail(row, Text("Chosen chats: %1", "Выбранные чаты: %1")
				.arg(config["peers"].toArray().size()));
		} else {
			AddDetail(row, Text("News tab: Added and For you, public channels only.",
				"Вкладка «Новости»: «Добавленные» и «Для вас», только открытые каналы."));
		}
		AddLine(row, Text("Schedule", "Расписание"), &st::menuIconSchedule, [=] {
			ShowEditor(controller, folderId, config, u"edit"_q, refresh);
		}, ScheduleText(config));
		AddLine(row, Text("Make now", "Сделать сейчас"), &st::menuIconAiPrompt, [=] {
			if (config["provider"].toString() != ActiveProvider().id) {
				ShowEditor(controller, folderId, config, u"run_now"_q, refresh);
			} else {
				SubmitControl(box, controller, state, config, u"run_now"_q);
			}
		});
		AddDangerLine(row, Text("Delete", "Удалить"), &st::menuIconDeleteAttention, [=] {
			SubmitControl(box, controller, state, config, u"delete"_q);
		});
		AddGap(row);
	}
	if (Enabled() && list.size() < 10) {
		AddLine(state->rows, Text("Add digest", "Добавить сводку"), &st::menuIconAdd,
			[=] { ShowSources(controller, refresh); });
	}
}

} // namespace

void ShowDigests(Window::SessionController *controller) {
	if (!controller || SigningIn()) {
		return;
	}
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Digests", "Сводки")));
		box->setWidth(st::boxWideWidth);
		const auto state = box->lifetime().make_state<DigestList>();
		state->rows = AddRows(box);
		state->rows->setObjectName(u"assistant-digests"_q);
		FillList(box, controller, state);
		Changes() | rpl::on_next([=] {
			if (SigningIn()) {
				box->closeBox();
			} else if (!state->running) {
				InvokeQueued(box, [=] { FillList(box, controller, state); });
			}
		}, box->lifetime());
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
	}));
}

void ShowFolderDigest(Window::SessionController *controller, int folderId) {
	if (!controller || !Enabled() || SigningIn() || folderId <= 0) {
		return;
	}
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
		const auto title = FolderName(&controller->session(), folderId);
		if (title.isEmpty()) {
			box->closeBox();
			return;
		}
		box->setTitle(rpl::single(Text("Digest · ", "Сводка · ") + ToolMessageText(title)));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto open = [=](QString change) {
			const auto window = controller;
			const auto folder = folderId;
			const auto config = FolderDigest(&window->session(), folder);
			if (change == u"create"_q && !config.isEmpty()) {
				change = u"edit"_q;
			}
			box->closeBox();
			ShowEditor(window, folder, config, change, {});
		};
		AddLine(rows, Text("Make now", "Сделать сейчас"), &st::menuIconAiPrompt, [=] { open(u"run_now"_q); });
		AddLine(rows, Text("Every day…", "Каждый день…"), &st::menuIconSchedule, [=] { open(u"create"_q); });
		box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
	}));
}

void ShowDigestProgress(Main::Session *session, QString id) {
	if (!session || id.isEmpty()) {
		return;
	}
	const auto window = session->tryResolveWindow();
	if (!window || &window->session() != session) {
		return;
	}
	crl::on_main(window, [=] {
		if (&window->session() != session || !Enabled() || SigningIn()) {
			return;
		}
		window->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
			box->setTitle(rpl::single(Text("Digest", "Сводка")));
			box->setWidth(st::boxWideWidth);
			const auto rows = AddRows(box);
			const auto label = AddParagraph(rows, Text("Thinking…", "Думаю…"));
			label->setObjectName(u"assistant-digest-progress"_q);
			const auto stop = AddMainButton(rows, Text("Stop", "Остановить"), [=] {
				if (DigestRunning(session, id)) {
					StopDigest(session, id);
				}
			});
			stop->setObjectName(u"assistant-digest-stop"_q);
			const auto refresh = [=] {
				const auto running = DigestRunning(session, id);
				const auto progress = DigestProgress(session, id);
				label->setText(progress.isEmpty()
					? running ? Text("Thinking…", "Думаю…")
						: Text("Finished", "Работа завершена")
					: progress);
				stop->setVisible(running);
			};
			DigestUpdates() | rpl::on_next(refresh, box->lifetime());
			Changes() | rpl::on_next([=] {
				if (!Enabled() || SigningIn() || &window->session() != session) {
					box->closeBox();
				}
			}, box->lifetime());
			box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
			refresh();
		}));
	});
}

} // namespace HqAi
