#include "ayu/ai/hq_ai_cards.h"

#include "ayu/ai/hq_ai_action.h"
#include "ayu/ai/hq_ai_chat_row.h"
#include "ayu/ai/hq_ai_dialog.h"
#include "ayu/ai/hq_ai_file_strip.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/invoke_queued.h"
#include "history/history.h"
#include "data/data_peer.h"
#include "main/main_session.h"
#include "ui/boxes/choose_date_time.h"
#include "ui/controls/userpic_button.h"
#include "ui/painter.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/wrap/vertical_layout.h"
#include "ui/wrap/slide_wrap.h"
#include "window/window_session_controller.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_chat.h"
#include "styles/style_chat_helpers.h"
#include "styles/style_menu_icons.h"

#include <algorithm>

#include <QtCore/QLocale>
#include <QtGui/QTextLayout>

namespace HqAi {
namespace {

QString Visible(QString text) {
	for (auto &ch : text) {
		if (ch.category() == QChar::Other_Format
			|| (ch.category() == QChar::Other_Control && ch != '\n' && ch != '\t')) {
			ch = QChar(' ');
		}
	}
	return text;
}

class Preview final : public Ui::RpWidget {
public:
	Preview(QWidget *parent, QString text)
	: RpWidget(parent)
	, _full(Visible(std::move(text)))
	, _label(this, _full, st::hqAiText)
	, _hidden(this, st::hqAiSubText)
	, _expand(this, rpl::single(Text("Show all", "Показать всё")), st::hqAiLightButton) {
		_label.setSelectable(true);
		_label.setContextCopyText(Text("Copy", "Копировать"));
		_expand.setObjectName(u"assistant-action-expand"_q);
		_expand.setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
		_expand.setClickedCallback([=] {
			_open = true;
			resizeToWidth(width());
		});
		_label.show();
	}

private:
	int resizeGetHeight(int width) override {
		auto end = int(_full.size());
		if (!_open && width > 0) {
			const auto measured = QString(_full).replace('\n', QChar::LineSeparator);
			auto layout = QTextLayout(measured, st::hqAiText.style.font->f);
			auto option = QTextOption();
			option.setWrapMode(QTextOption::WrapAtWordBoundaryOrAnywhere);
			layout.setTextOption(option);
			auto lastStart = 0;
			layout.beginLayout();
			for (auto i = 0; i != 12; ++i) {
				auto line = layout.createLine();
				if (!line.isValid()) {
					break;
				}
				line.setLineWidth(width);
				lastStart = line.textStart();
				end = lastStart + line.textLength();
			}
			layout.endLayout();
			if (end < _full.size()) {
				while (end > lastStart && (_full[end - 1].isSpace()
					|| st::hqAiText.style.font->width(
						_full.mid(lastStart, end - lastStart) + QChar(0x2026)) > width)) {
					--end;
				}
				if (end > lastStart && _full[end - 1].isHighSurrogate()) {
					--end;
				}
			}
		}
		const auto shortened = end < _full.size();
		_label.setText(shortened ? _full.left(end) + QChar(0x2026) : _full);
		_label.resizeToWidth(width);
		auto height = _label.height();
		_hidden.setVisible(shortened);
		_expand.setVisible(shortened);
		if (shortened) {
			_hidden.setText(Text("%1 characters hidden", "Скрыто знаков: %1")
				.arg(_full.size() - end));
			_hidden.resizeToWidth(width);
			_hidden.move(0, height + st::hqAiButtonSkip);
			_expand.setFullWidth(width);
			_expand.move(0, _hidden.y() + _hidden.height() + st::hqAiButtonSkip);
			height = _expand.y() + _expand.height();
		}
		return height;
	}

	QString _full;
	Ui::FlatLabel _label;
	Ui::FlatLabel _hidden;
	Ui::RoundButton _expand;
	bool _open = false;

};

QString ChatQuantity(int count, bool afterFrom, bool channels) {
	if (!Ayu::UseRussian()) {
		return QString::number(count) + (channels
			? (count == 1 ? u" channel"_q : u" channels"_q)
			: (count == 1 ? u" chat"_q : u" chats"_q));
	}
	const auto one = count % 10 == 1 && count % 100 != 11;
	const auto few = count % 10 >= 2 && count % 10 <= 4
		&& (count % 100 < 12 || count % 100 > 14);
	const auto noun = channels
		? (afterFrom ? (one ? u" канала"_q : u" каналов"_q)
			: one ? u" канал"_q : few ? u" канала"_q : u" каналов"_q)
		: (afterFrom ? (one ? u" чата"_q : u" чатов"_q)
			: one ? u" чат"_q : few ? u" чата"_q : u" чатов"_q);
	return QString::number(count) + noun;
}

QString Primary(const ActionCard &card, int count) {
	const auto change = card.args["change"].toString();
	if (card.name == u"remove_chats"_q) {
		const auto channels = std::all_of(card.chats.begin(), card.chats.end(),
			[](History *history) { return history && history->peer->isBroadcast(); });
		if (change == u"leave"_q) {
			return Text("Leave %1", "Выйти из %1").arg(ChatQuantity(count, true, channels));
		} else if (change == u"clear_history"_q) {
			return Text("Clear history in %1", "Очистить историю в чатах: %1").arg(count);
		} else if (change == u"delete_chat"_q) {
			return Text("Delete %1", "Удалить %1").arg(ChatQuantity(count, false, false));
		}
		return (change == u"block"_q
			? Text("Block chats: %1", "Заблокировать чаты: %1")
			: Text("Unblock chats: %1", "Разблокировать чаты: %1")).arg(count);
	}
	if (card.name == u"organize_chats"_q) {
		const auto verb = change == u"mark_read"_q ? Text("Mark read", "Отметить прочитанными")
			: change == u"mark_unread"_q ? Text("Mark unread", "Отметить непрочитанными")
			: change == u"archive"_q ? Text("Archive", "Убрать в архив")
			: change == u"unarchive"_q ? Text("Unarchive", "Вернуть из архива")
			: change == u"pin"_q ? Text("Pin", "Закрепить")
			: change == u"unpin"_q ? Text("Unpin", "Открепить")
			: change == u"mute"_q ? Text("Mute", "Выключить звук")
			: change == u"unmute"_q ? Text("Unmute", "Включить звук")
			: change == u"add_to_folder"_q ? Text("Add to folder", "Добавить в папку")
			: change == u"remove_from_folder"_q ? Text("Remove from folder", "Убрать из папки")
			: change == u"ghost_on"_q ? Text("Enable ghost mode", "Включить призрака")
			: Text("Disable ghost mode", "Выключить призрака");
		return verb + u" · "_q + QString::number(count);
	}
	if (card.name == u"manage_digest"_q) {
		if (change == u"create"_q) return Text("Create digest", "Создать сводку");
		if (change == u"edit"_q) return Text("Save digest", "Сохранить сводку");
		if (change == u"pause"_q) return Text("Pause digest", "Приостановить сводку");
		if (change == u"resume"_q) return Text("Resume digest", "Возобновить сводку");
		if (change == u"run_now"_q) return Text("Run now", "Сделать сейчас");
		return Text("Delete digest", "Удалить сводку");
	}
	if (card.name == u"create_group"_q) return Text("Create group · %1", "Создать группу · %1").arg(count);
	if (card.name == u"send_message"_q) return Text("Send", "Отправить");
	if (card.name == u"remind"_q) return Text("Remind me", "Напомнить");
	if (card.name == u"forward_messages"_q) return Text("Forward", "Переслать");
	if (card.name == u"edit_message"_q) return Text("Save changes", "Сохранить изменения");
	if (card.name == u"save_draft"_q) return card.lines.empty()
		? Text("Put in input field", "Положить в поле ввода") : Text("Replace", "Заменить");
	if (card.name == u"create_poll"_q) return Text("Send poll", "Отправить опрос");
	if (card.name == u"open_chat"_q || card.name == u"open_screen"_q) return Text("Open", "Открыть");
	if (card.name == u"cancel_scheduled"_q) return Text("Cancel scheduled: %1", "Отменить отложенные: %1")
		.arg(card.args["messages"].toArray().size());
	if (card.name == u"manage_folder"_q) return change == u"create"_q
		? Text("Create folder", "Создать папку") : change == u"rename"_q
		? Text("Rename folder", "Переименовать папку") : Text("Delete folder", "Удалить папку");
	if (card.name == u"message_action"_q) return change == u"react"_q
		? Text("React", "Поставить реакцию") : change == u"unreact"_q
		? Text("Remove reaction", "Убрать реакцию") : change == u"pin"_q
		? Text("Pin", "Закрепить") : change == u"unpin"_q
		? Text("Unpin", "Открепить") : Text("Save to Saved Messages", "В Избранное");
	if (card.name == u"delete_messages"_q) return Text("Delete %1", "Удалить %1").arg(MessageCount(
		card.args["messages"].toArray().size(), Ayu::UseRussian()));
	return Text("Apply", "Применить");
}

QString Outcome(const ActionCard &card) {
	switch (card.state) {
	case ActionState::Waiting: return {};
	case ActionState::Running: return Text("Working…", "Выполняю…");
	case ActionState::Done: return card.result.isEmpty() ? Text("Done", "Готово") : card.result;
	case ActionState::Failed: return card.result.isEmpty()
		? Text("Could not complete the action. Try asking again.",
			"Не получилось. Попросите ещё раз.") : card.result;
	case ActionState::Declined: return Text("Cancelled", "Отменено");
	case ActionState::Skipped: return Text("Skipped", "Пропущено");
	case ActionState::Expired: return Text("Expired", "Устарело");
	case ActionState::Unknown: return Text("I don't know if it completed. Check the chat.",
		"Не знаю, выполнилось ли. Проверьте в чате.");
	}
	Unexpected("ActionCard state");
}

} // namespace

void AddCard(
		not_null<Ui::VerticalLayout*> layout,
		not_null<Window::SessionController*> controller,
		Dialog *dialog,
		const ActionCard &card) {
	const auto outer = layout->add(object_ptr<Ui::VerticalLayout>(layout),
		st::msgPadding, style::al_left);
	outer->setNaturalWidth(st::msgMaxWidth);
	outer->setObjectName(u"assistant-action-"_q + card.id);
	outer->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(outer);
		PaintChatBubble(p, controller, outer->rect(), outer->width());
	}, outer->lifetime());
	const auto inner = outer->add(object_ptr<Ui::VerticalLayout>(outer),
		st::msgPadding, style::al_justify);
	const auto label = [=](QString text, bool small = false, int left = 0) {
		const auto result = inner->add(object_ptr<Ui::FlatLabel>(
			inner, Visible(std::move(text)), small ? st::hqAiSubText : st::hqAiText),
			QMargins(left, st::hqAiButtonSkip, 0, 0), style::al_justify);
		result->setSelectable(true);
		return result;
	};
	const auto button = [=](QString text, Fn<void()> callback, bool primary = false) {
		const auto result = inner->add(object_ptr<Ui::RoundButton>(inner,
			rpl::single(std::move(text)), primary ? st::hqAiButton : st::hqAiLightButton),
			QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
		result->setTextTransform(Ui::RoundButtonTextTransform::NoTransform);
		result->setClickedCallback([=] { InvokeQueued(result, callback); });
		inner->widthValue() | rpl::on_next([=](int width) {
			result->setFullWidth(std::max(width, 1));
		}, result->lifetime());
		return result;
	};
	if (card.name == u"arrange_folders"_q) {
		struct FolderChoice {
			int index = 0;
			QJsonObject original;
			Ui::Checkbox *selected = nullptr;
			Ui::InputField *name = nullptr;
			Ui::FlatLabel *status = nullptr;
			Ui::RoundButton *expand = nullptr;
			Ui::SlideWrap<Ui::VerticalLayout> *body = nullptr;
			bool exists = false;
			std::vector<std::pair<QString, Ui::Checkbox*>> chats;
		};
		const auto waiting = card.state == ActionState::Waiting;
		const auto choices = std::make_shared<std::vector<FolderChoice>>();
		const auto folders = card.args["folders"].toArray();
		const auto snapshots = card.snapshot["folders"].toArray();
		for (auto i = 0; i != folders.size(); ++i) {
			auto folder = FolderChoice();
			folder.index = i;
			folder.original = folders[i].toObject();
			folder.exists = (i < snapshots.size() ? snapshots[i] : QJsonValue()).toObject()["exists"].toBool();
			const auto originalName = Visible(folder.original["name"].toString());
			const auto emoji = folder.original["emoji"].toString().isEmpty()
				? u"📁"_q : Visible(folder.original["emoji"].toString());
			if (waiting) {
				folder.selected = inner->add(object_ptr<Ui::Checkbox>(inner,
					rpl::single((emoji.isEmpty() ? QString() : emoji + ' ') + originalName), true),
					QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
				folder.selected->setAllowTextLines(0);
				folder.selected->setObjectName(u"assistant-arrange-folder"_q);
			} else {
				label((emoji.isEmpty() ? QString() : emoji + ' ') + originalName);
			}
			folder.status = label(folder.exists
				? Text("Add to existing folder", "Добавлю в существующую")
				: Text("New folder", "Новая"), true);
			if (waiting) {
				const auto editor = inner->add(object_ptr<Ui::SlideWrap<Ui::InputField>>(inner,
					object_ptr<Ui::InputField>(inner, st::hqAiCardField,
						Ui::InputField::Mode::SingleLine)), style::al_justify);
				folder.name = editor->entity();
				folder.name->setObjectName(u"assistant-arrange-name"_q);
				folder.name->setMaxLength(12);
				folder.name->setText(originalName);
				editor->toggle(false, anim::type::instant);
				const auto edit = inner->add(object_ptr<Ui::LinkButton>(inner,
					Text("Edit name", "Изменить имя")),
					QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_left);
				edit->setObjectName(u"assistant-arrange-edit"_q);
				const auto field = folder.name;
				edit->setClickedCallback([=] {
					editor->toggle(true, anim::type::instant);
					field->setFocus();
				});
			}
			const auto body = inner->add(object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(inner,
				object_ptr<Ui::VerticalLayout>(inner)), style::al_justify);
			folder.body = body;
			const auto rows = body->entity();
			for (const auto &chat : folder.original["chats"].toArray()) {
				const auto history = dialog->labels().history(chat.toString());
				if (!history || !Allowed(history)) {
					if (waiting) {
						const auto check = rows->add(object_ptr<Ui::Checkbox>(rows,
							rpl::single(Text("Unavailable chat", "Чат недоступен")), true),
							QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
						check->setAllowTextLines(0);
						folder.chats.emplace_back(chat.toString(), check);
					} else {
						rows->add(object_ptr<Ui::FlatLabel>(rows,
							Text("Unavailable chat", "Чат недоступен"), st::hqAiSubText),
							QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
					}
					continue;
				}
				const auto photo = Ui::CreateChild<Ui::UserpicButton>(rows,
					history->peer, st::previewUserpic);
				const auto skip = photo->width() + st::boxLittleSkip;
				auto row = static_cast<Ui::RpWidget*>(nullptr);
				const auto title = Visible(ChatTitle(history, Ayu::UseRussian()));
				if (waiting) {
					const auto check = rows->add(object_ptr<Ui::Checkbox>(rows,
						rpl::single(title), true),
						QMargins(skip, st::hqAiButtonSkip, 0, 0), style::al_justify);
					check->setAllowTextLines(0);
					check->setObjectName(u"assistant-arrange-chat"_q);
					folder.chats.emplace_back(chat.toString(), check);
					row = check;
				} else {
					row = rows->add(object_ptr<Ui::FlatLabel>(rows, title, st::hqAiText),
						QMargins(skip, st::hqAiButtonSkip, 0, 0), style::al_justify);
				}
				row->setMinimumHeight(photo->height());
				row->geometryValue() | rpl::on_next([=](QRect rect) {
					photo->move(0, rect.y());
				}, photo->lifetime());
				photo->setAttribute(Qt::WA_TransparentForMouseEvents);
				photo->show();
				photo->raise();
			}
			body->toggle(false, anim::type::instant);
			folder.expand = button(Text("Chats: %1", "Чатов: %1")
				.arg(folder.original["chats"].toArray().size()) + u" ▾"_q, [] {});
			const auto expand = folder.expand;
			const auto checks = folder.chats;
			const auto total = folder.original["chats"].toArray().size();
			expand->setClickedCallback([=] {
				body->toggle(!body->toggled(), anim::type::instant);
				const auto count = waiting ? std::count_if(checks.begin(), checks.end(),
					[](const auto &chat) { return chat.second->checked(); }) : total;
				expand->setText(rpl::single(Text("Chats: %1", "Чатов: %1").arg(count)
					+ (body->toggled() ? u" ▴"_q : u" ▾"_q)));
			});
			folder.expand->setObjectName(u"assistant-arrange-expand"_q);
			choices->push_back(std::move(folder));
		}
		if (!card.detail.isEmpty()) {
			label(card.detail, true);
		}
		if (!waiting) {
			label(Outcome(card));
			if (!card.undo.isEmpty() && (card.state == ActionState::Done || card.state == ActionState::Failed)) {
				button(Text("Undo", "Вернуть"), [=] { dialog->undo(card.id); })
					->setObjectName(u"assistant-action-undo"_q);
			}
			return;
		}
		const auto primary = button(Text("Create folders", "Создать папки"), [=] {
			auto selected = QJsonArray();
			for (const auto &folder : *choices) {
				if (!folder.selected->checked()) {
					continue;
				}
				auto chats = QJsonArray();
				for (const auto &[id, check] : folder.chats) {
					if (check->checked()) {
						chats.append(id);
					}
				}
				const auto name = folder.name->getTextWithTags().text.trimmed();
				if (name.isEmpty() || chats.empty()) {
					controller->showToast(Text("Give every selected folder a name and at least one chat.",
						"У каждой выбранной папки должны быть имя и хотя бы один чат."));
					return;
				}
				selected.append(QJsonObject{ {"name", name}, {"emoji", folder.original["emoji"]},
					{"chats", chats}, {"index", folder.index} });
			}
			if (!selected.empty()) {
				dialog->arrange(card.id, std::move(selected));
			}
		}, true);
		primary->setObjectName(u"assistant-action-accept"_q);
		const auto update = [=] {
			auto count = 0;
			for (const auto &folder : *choices) {
				count += folder.selected->checked();
				const auto enabled = folder.selected->checked();
				folder.name->setEnabled(enabled);
				auto chats = 0;
				for (const auto &[id, check] : folder.chats) {
					chats += check->checked();
					check->setEnabled(enabled);
				}
				folder.expand->setText(rpl::single(Text("Chats: %1", "Чатов: %1").arg(chats)
					+ (folder.body->toggled() ? u" ▴"_q : u" ▾"_q)));
				const auto name = folder.name->getTextWithTags().text.trimmed();
				const auto emoji = folder.original["emoji"].toString().isEmpty()
					? u"📁"_q : Visible(folder.original["emoji"].toString());
				folder.selected->setText((emoji.isEmpty() ? QString() : emoji + ' ')
					+ name + u" · "_q + ChatQuantity(chats, false, false));
				folder.status->setText(name != folder.original["name"].toString()
					? Text("Name changed; the folder will be checked before applying.",
						"Имя изменено, перед выполнением проверю папку.")
					: folder.exists ? Text("Add to existing folder", "Добавлю в существующую")
					: Text("New folder", "Новая"));
			}
			const auto one = count % 10 == 1 && count % 100 != 11;
			const auto few = count % 10 >= 2 && count % 10 <= 4 && (count % 100 < 12 || count % 100 > 14);
			primary->setText(rpl::single(Ayu::UseRussian()
				? QString::number(count).prepend(u"Создать "_q) + (one ? u" папку"_q : few ? u" папки"_q : u" папок"_q)
				: (count == 1 ? Text("Create %1 folder", "Создать папку: %1")
					: Text("Create %1 folders", "Создать папки: %1")).arg(count)));
			primary->setEnabled(count > 0);
		};
		for (const auto &folder : *choices) {
			folder.selected->checkedChanges() | rpl::on_next([=] { update(); }, primary->lifetime());
			folder.name->changes() | rpl::on_next([=] { update(); }, primary->lifetime());
			for (const auto &chat : folder.chats) {
				chat.second->checkedChanges() | rpl::on_next([=] { update(); }, primary->lifetime());
			}
		}
		update();
		button(Text("Cancel", "Отмена"), [=] {
			dialog->decide(card.id, false, card.text, card.at, {}, false);
		})->setObjectName(u"assistant-action-decline"_q);
		return;
	}
	const auto removing = card.name == u"remove_chats"_q;
	const auto grouping = card.name == u"create_group"_q;
	const auto destructive = removing || card.name == u"delete_messages"_q
		|| card.name == u"cancel_scheduled"_q
		|| ((card.name == u"manage_folder"_q || card.name == u"manage_digest"_q)
			&& card.args["change"] == u"delete"_q);
	const auto icon = destructive ? &st::menuIconDeleteAttention
		: (card.name == u"forward_messages"_q) ? &st::menuIconForward
		: (card.name == u"organize_chats"_q) ? &st::menuIconArchive
		: &st::menuIconSend;
	const auto title = label(card.title, false, icon->width() + st::boxLittleSkip);
	if (destructive) {
		title->setTextColorOverride(st::attentionButtonFg->c);
	}
	inner->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(inner);
		icon->paint(p, 0, title->y(), inner->width());
	}, inner->lifetime());
	auto checks = std::vector<std::pair<History*, Ui::Checkbox*>>();
	const auto choosing = (card.name == u"organize_chats"_q || removing || grouping)
		&& card.state == ActionState::Waiting;
	for (auto i = 0; i != int(card.chats.size()); ++i) {
		const auto history = card.chats[i];
		if (!history || !Allowed(history)) {
			label(Text("Unavailable chat", "Чат недоступен"));
			continue;
		}
		const auto photo = Ui::CreateChild<Ui::UserpicButton>(
			inner, history->peer, st::previewUserpic);
		const auto skip = photo->width() + st::boxLittleSkip;
		auto row = static_cast<Ui::RpWidget*>(nullptr);
		if (choosing) {
			const auto check = inner->add(object_ptr<Ui::Checkbox>(inner,
				rpl::single(removing && i < card.lines.size()
					? card.lines[i] : Visible(ChatTitle(history, Ayu::UseRussian()))),
				!removing || std::find(card.selected.begin(), card.selected.end(), history) != card.selected.end()),
				QMargins(skip, st::hqAiButtonSkip, 0, 0), style::al_justify);
			check->setObjectName(u"assistant-action-chat"_q);
			check->setAllowTextLines(0);
			checks.emplace_back(history, check);
			row = check;
		} else {
			row = label(ChatTitle(history, Ayu::UseRussian()), false, skip);
		}
		row->setMinimumHeight(photo->height());
		row->geometryValue() | rpl::on_next([=](QRect rect) {
			photo->move(0, rect.y());
		}, photo->lifetime());
		photo->setAttribute(Qt::WA_TransparentForMouseEvents);
		photo->show();
		photo->raise();
	}
	if (!card.detail.isEmpty()) {
		label(card.detail, true);
	}
	const auto editing = card.name == u"edit_message"_q;
	const auto drafting = card.name == u"save_draft"_q;
	if ((editing || drafting) && !card.lines.empty()) {
		label(editing ? Text("Before", "Было") : Text("Currently in the input field", "Сейчас в поле ввода"), true);
		inner->add(object_ptr<Preview>(inner, card.lines.join('\n')),
			QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
	}
	if (editing || drafting) {
		label(editing ? Text("After", "Станет") : Text("New text", "Новый текст"), true);
	}
	const auto forwarding = card.name == u"forward_messages"_q && !card.lines.empty();
	const auto text = forwarding || (removing && choosing)
		? QString()
		: card.name == u"create_poll"_q
		? card.text + '\n' + card.lines.join('\n')
		: card.text.isEmpty() ? card.lines.join('\n') : card.text;
	if (!card.files.empty()) {
		const auto files = inner->add(object_ptr<FileStrip>(inner, true),
			QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
		files->setFiles(card.files, {});
	}
	const auto preview = inner->add(object_ptr<Ui::SlideWrap<Ui::VerticalLayout>>(inner,
		object_ptr<Ui::VerticalLayout>(inner)),
		QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
	const auto previews = preview->entity();
	if (forwarding) {
		for (const auto &line : card.lines) {
			previews->add(object_ptr<Preview>(previews, line), style::al_justify);
		}
		preview->toggle(false, anim::type::instant);
		button(Text("Show messages", "Показать сообщения"), [=] {
			preview->toggle(!preview->toggled(), anim::type::instant);
		});
	} else if (!text.isEmpty()) {
		previews->add(object_ptr<Preview>(previews, text), style::al_justify);
	} else {
		preview->toggle(false, anim::type::instant);
	}
	if (card.state != ActionState::Waiting) {
		label(Outcome(card));
		if ((card.state == ActionState::Unknown
			|| ((drafting || card.name == u"open_chat"_q) && card.state == ActionState::Done))
			&& !card.chats.empty()) {
			const auto history = card.chats.front();
			const auto target = card.name == u"open_chat"_q
				? MsgId(card.snapshot["message"].toString().toLongLong()) : MsgId();
			button(Text("Open chat", "Открыть чат"), [=] {
				if (history && Allowed(history)) {
					controller->showPeerHistory(history->peer, Window::SectionShow::Way::Forward,
						target ? target : MsgId(ShowAtUnreadMsgId));
				}
			})->setObjectName(u"assistant-action-open"_q);
		}
		if (!card.undo.isEmpty() && (card.state == ActionState::Done || card.state == ActionState::Failed)) {
			button(Text("Undo", "Вернуть"), [=] { dialog->undo(card.id); })
				->setObjectName(u"assistant-action-undo"_q);
		}
		return;
	}
	const auto time = std::make_shared<QDateTime>(card.at);
	const auto timed = card.name == u"send_message"_q || card.name == u"remind"_q;
	const auto digest = card.name == u"manage_digest"_q;
	const auto digestChange = card.args["change"].toString();
	const auto digestEditor = digest && (digestChange == u"create"_q
		|| digestChange == u"edit"_q || digestChange == u"resume"_q
		|| digestChange == u"run_now"_q);
	const auto editable = timed || editing || drafting || digestEditor;
	auto future = static_cast<Ui::Checkbox*>(nullptr);
	auto field = static_cast<Ui::InputField*>(nullptr);
	if (editable) {
		if (digestEditor) {
			label(Text("What to focus on", "На что смотреть"), true);
		}
		const auto wrap = inner->add(object_ptr<Ui::SlideWrap<Ui::InputField>>(inner,
			object_ptr<Ui::InputField>(inner, st::hqAiCardField,
				Ui::InputField::Mode::MultiLine)), style::al_justify);
		field = wrap->entity();
		field->setObjectName(digestEditor ? u"assistant-digest-focus"_q : u"assistant-action-editor"_q);
		field->setMaxLength(digestEditor ? 500 : 4096);
		field->setMaxHeight(12 * st::hqAiText.style.font->height);
		field->setText(card.text);
		wrap->toggle(digestEditor, anim::type::instant);
		if (digestEditor) {
			preview->toggle(false, anim::type::instant);
		}
		if (digestEditor && card.snapshot["config"].toObject()["source"].toString("folder") == "folder") {
			future = inner->add(object_ptr<Ui::Checkbox>(inner,
				rpl::single(Text("Include chats I add to the folder later",
					"Чаты, которые добавлю в папку позже, тоже")),
				card.snapshot["config"].toObject()["future"].toBool(true)),
				QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_justify);
			future->setAllowTextLines(0);
			future->setObjectName(u"assistant-digest-future"_q);
		} else if (!digestEditor) {
			const auto edit = button(Text("Edit", "Изменить"), [=] {
				preview->toggle(false, anim::type::instant);
				wrap->toggle(true, anim::type::instant);
				field->setFocus();
			});
			edit->setObjectName(u"assistant-action-edit"_q);
		}
	}
	if (timed) {
		const auto timeText = [=] {
			if (!time->isValid()) {
				return Text("Send now", "Отправить сейчас");
			}
			const auto tomorrow = time->date() == QDate::currentDate().addDays(1);
			const auto formatted = tomorrow
				? time->toString(u"HH:mm"_q) + Text(", tomorrow", ", завтра")
				: QLocale(Ayu::UseRussian() ? "ru_RU" : "en_US")
					.toString(*time, u"HH:mm, d MMMM"_q);
			return Text("Send at %1", "Отправить в %1").arg(formatted);
		};
		const auto when = button(timeText(), [] {});
		when->setObjectName(u"assistant-action-time"_q);
		when->setClickedCallback([=] {
			controller->show(Box([=](not_null<Ui::GenericBox*> box) {
				Ui::ChooseDateTimeBox(box, {
					.title = rpl::single(Text("Send at", "Отправить в")),
					.submit = rpl::single(Text("Choose", "Выбрать")),
					.done = crl::guard(when, [=](TimeId value) {
						*time = QDateTime::fromSecsSinceEpoch(value);
						when->setText(rpl::single(timeText()));
						box->closeBox();
					}),
					.time = time->isValid() ? TimeId(time->toSecsSinceEpoch()) : 0,
				});
			}));
		});
	}
	const auto decide = [=](bool accept, bool remember) {
		auto chosen = std::vector<History*>();
		for (const auto &[history, check] : checks) {
			if (check->checked()) {
				chosen.push_back(history);
			}
		}
		const auto content = field ? field->getTextWithTags().text : card.text;
		if (accept && editable && !digestEditor && content.trimmed().isEmpty() && card.files.empty()) {
			field->setFocus();
			return;
		} else if (accept && choosing && chosen.empty()) {
			controller->showToast(Text("Select at least one chat.", "Выберите хотя бы один чат."));
			return;
		}
		const auto history = card.chats.empty() ? nullptr : card.chats.front();
		const auto message = MsgId(card.snapshot["message"].toString().toLongLong());
		const auto open = accept && card.name == u"open_chat"_q;
		const auto screen = accept && card.name == u"open_screen"_q
			? card.args["screen"].toString() : QString();
		const auto navigate = crl::guard(controller, [=] {
			if (!screen.isEmpty()) {
				OpenScreen(controller, screen);
			} else if (open && history && Allowed(history)) {
				controller->showPeerHistory(history->peer, Window::SectionShow::Way::Forward,
					message ? message : MsgId(ShowAtUnreadMsgId));
			}
		});
		const auto id = card.id;
		const auto option = digest
			? (future ? future->checked() : card.snapshot["config"].toObject()["future"].toBool(true))
			: remember;
		dialog->decide(id, accept, content, *time, std::move(chosen), option);
		if ((open || !screen.isEmpty())
			&& std::any_of(dialog->cards().begin(), dialog->cards().end(), [&](const ActionCard &value) {
				return value.id == id && value.state == ActionState::Done;
			})) {
			navigate();
		}
	};
	const auto primary = button(Primary(card, int(checks.size())), [=] { decide(true, false); }, true);
	if (choosing) {
		const auto update = [=] {
			const auto count = int(std::count_if(checks.begin(), checks.end(),
				[](const auto &entry) { return entry.second->checked(); }));
			primary->setText(rpl::single(Primary(card, count)));
			primary->setEnabled(count > 0);
		};
		for (const auto &entry : checks) {
			entry.second->checkedChanges() | rpl::on_next([=] { update(); }, primary->lifetime());
		}
		update();
	}
	primary->setObjectName(u"assistant-action-accept"_q);
	if (destructive) {
		primary->setTextFgOverride(st::attentionButtonFg->c);
		primary->setBrushOverride(st::attentionButtonBgOver->c);
		primary->setRippleOverride(st::attentionButtonBgRipple->c);
	}
	button(Text("Cancel", "Отмена"), [=] { decide(false, false); })
		->setObjectName(u"assistant-action-decline"_q);
	const auto change = card.args["change"].toString();
	if (card.name == u"organize_chats"_q && choosing && (change == u"mark_read"_q || change == u"archive"_q
		|| change == u"unarchive"_q || change == u"mute"_q || change == u"unmute"_q
		|| change == u"pin"_q || change == u"unpin"_q || change == u"mark_unread"_q)) {
		const auto link = inner->add(object_ptr<Ui::LinkButton>(inner,
			Text("Don't ask again", "Больше не спрашивать")),
			QMargins(0, st::hqAiButtonSkip, 0, 0), style::al_left);
		link->setObjectName(u"assistant-action-always"_q);
		link->setClickedCallback([=] { InvokeQueued(link, [=] { decide(true, true); }); });
	}
}

} // namespace HqAi
