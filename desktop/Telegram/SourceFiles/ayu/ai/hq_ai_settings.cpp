#include "ayu/ai/hq_ai_settings.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_boxes.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_commands.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_mascot.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_provider_box.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/invoke_queued.h"
#include "crl/crl_on_main.h"
#include "core/click_handler_types.h"
#include "lang/lang_instance.h"
#include "lang/lang_keys.h"
#include "ui/boxes/confirm_box.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/popup_menu.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"

#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"
#include "styles/style_widgets.h"

#include <QDesktopServices>

#include <algorithm>

namespace HqAi {
namespace {

struct State {
	rpl::variable<QString> notice;
	rpl::variable<QString> modelName;
	std::vector<Model> models;
	QString provider;
	Fn<void()> refresh;
	int generation = 0;
	bool catalogRequested = false;
	bool queued = false;
	bool signingIn = false;
	bool checking = false;
};

rpl::producer<QString> Value(const char *en, const char *ru) {
	return rpl::single(rpl::empty) | rpl::then(
		Lang::GetInstance().updated()
	) | rpl::map([=] { return Text(en, ru); });
}

void OpenUsage() {
	QDesktopServices::openUrl(QUrl(u"https://chatgpt.com/settings/usage"_q));
}

QString LevelName(const QString &level) {
	if (level == u"none"_q) return Text("None", "Без размышлений");
	if (level == u"minimal"_q) return Text("Minimal", "Минимальный");
	if (level == u"low"_q) return Text("Low", "Низкий");
	if (level == u"medium"_q) return Text("Medium", "Средний");
	if (level == u"high"_q) return Text("High", "Высокий");
	if (level == u"xhigh"_q) return Text("Extra high", "Очень высокий");
	if (level == u"max"_q) return Text("Max", "Максимальный");
	return level;
}

QString LevelHint(const QString &level) {
	const auto local = ActiveProvider().local;
	if (level == u"none"_q) {
		return Text("Answers right away", "Отвечает сразу");
	} else if (level == u"minimal"_q) {
		return Text("Almost instant, for simple questions",
			"Почти сразу, для простых вопросов");
	} else if (level == u"low"_q) {
		return Text("Fast, enough for summaries and replies",
			"Быстро, хватает для пересказа и ответов");
	} else if (level == u"medium"_q) {
		return Text("Balances speed and depth", "Баланс скорости и глубины");
	} else if (level == u"high"_q) {
		return Text("Thorough, for difficult questions",
			"Вдумчиво, для сложных вопросов");
	} else if (level == u"xhigh"_q) {
		return local ? Text("Slow and detailed", "Долго и подробно")
			: Text("Slow and detailed, uses noticeably more",
				"Долго и подробно, расход заметно больше");
	} else if (level == u"max"_q) {
		return local ? Text("Deepest analysis, longest wait",
			"Самый глубокий разбор, ждать дольше всего")
			: Text("Deepest analysis, highest usage",
				"Самый глубокий разбор, самый большой расход");
	}
	return QString();
}

void SyncProvider(State *state) {
	const auto id = ActiveProvider().id;
	if (state->provider == id) {
		return;
	}
	state->provider = id;
	state->notice = QString();
	state->modelName = QString();
	state->models.clear();
	state->catalogRequested = false;
	state->checking = state->signingIn = false;
	++state->generation;
}

QString ProviderName() {
	const auto provider = ActiveProvider();
	return provider.subscription()
		? u"ChatGPT"_q : provider.name;
}

QString Privacy() {
	return Text("Names, times and message text are shared only when you allow it. Attached photos and files go with every question in that conversation. Phone numbers from profiles are never shared.",
		"Имена, время и текст сообщений передаются только с вашего разрешения. Прикреплённые фото и файлы уходят с каждым вопросом этого разговора. Номера телефонов из профилей не передаются.");
}

void AddProviderChoice(
		not_null<Ui::VerticalLayout*> rows,
		not_null<Window::SessionController*> controller) {
	AddLine(rows, Text("Answers with", "Чем отвечает"), &st::menuIconBot,
		[=] { ShowProviders(controller); }, ProviderName()
	)->setObjectName(u"assistant-providers"_q);
}

QString ModelNotes() {
	const auto provider = ActiveProvider();
	auto notes = QStringList();
	if (!provider.tools) {
		notes.push_back(Text("This model has no tools. Summaries, replies and commands work. In the assistant chat it only sees what you attach.",
			"Эта модель не умеет пользоваться инструментами. Пересказ, ответ и команды работают. В чате помощник видит только прикреплённое."));
	}
	if (provider.context > 0 && provider.context < 16000) {
		notes.push_back(Text("Context: %1 tokens. Long chats may not fit. Increase the context in your model server settings.",
			"Контекст: %1 токенов. Длинные чаты могут не поместиться. Увеличить контекст можно в настройках сервера модели.")
			.arg(provider.context));
	}
	return notes.join(u"\n\n"_q);
}

void ChooseModel(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		State *state) {
	SyncProvider(state);
	const auto generation = state->generation;
	const auto provider = ActiveProvider();
	Models(box, crl::guard(box, [=](std::vector<Model> models, Failure error) {
		if (generation != state->generation || provider.id != ActiveProvider().id
			|| !Enabled() || SigningIn()) {
			return;
		}
		if (!error.code.isEmpty()) {
			ShowFailure(controller, error);
			return;
		} else if (models.empty()) {
			controller->showToast(Text("No models are available from %1.",
				"У %1 нет доступных моделей.").arg(Recipient(provider)));
			return;
		}
		std::stable_sort(models.begin(), models.end(), [&](const Model &a, const Model &b) {
			const auto rank = [&](const QString &slug) {
				const auto index = provider.recent.indexOf(slug);
				return index < 0 ? provider.recent.size() : index;
			};
			return rank(a.slug) < rank(b.slug);
		});
		state->models = models;
		controller->show(Box([=](not_null<Ui::GenericBox*> choice) {
			choice->setTitle(Value("Model", "Модель"));
			choice->setWidth(st::boxWideWidth);
			const auto field = choice->addRow(object_ptr<Ui::InputField>(choice,
				st::defaultInputField, Value("Find a model", "Найти модель")));
			field->setObjectName(u"assistant-model-search"_q);
			const auto rows = AddRows(choice);
			const auto fill = [=] {
				rows->clear();
				if (provider.id != ActiveProvider().id || generation != state->generation || !Enabled()) {
					choice->closeBox();
					return;
				}
				const auto query = field->getLastText().trimmed();
				auto count = 0;
				auto recent = false;
				for (const auto &model : models) {
					if (!query.isEmpty() && !model.name.contains(query, Qt::CaseInsensitive)
						&& !model.slug.contains(query, Qt::CaseInsensitive)) {
						continue;
					}
					const auto used = provider.recent.contains(model.slug);
					if ((!count && used) || (recent && !used)) {
						AddHeader(rows, used
							? Text("Recent models", "Недавние модели")
							: Text("All models", "Все модели"));
					}
					recent = used;
					++count;
					AddLine(rows, {
						.title = model.name,
						.detail = (model.name == model.slug) ? QString() : model.slug,
						.radio = (ModelSlug() == model.slug),
					}, [=] {
						if (provider.id != ActiveProvider().id || generation != state->generation || !Enabled()) {
							return;
						}
						state->modelName = model.name;
						SelectModel(box, model.slug);
						choice->closeBox();
					});
				}
				if (!count) {
					AddParagraph(rows, Text("No models found.", "Модели не найдены."));
				}
			};
			field->changes() | rpl::on_next(fill, choice->lifetime());
			Changes() | rpl::on_next([=] { InvokeQueued(choice, fill); }, choice->lifetime());
			fill();
			choice->addButton(Value("Close", "Закрыть"), [=] { choice->closeBox(); });
			field->setFocus();
		}), Ui::LayerOption::KeepOther);
	}));
}

void StartSignIn(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		State *state,
		bool different) {
	state->notice = QString();
	state->models.clear();
	state->catalogRequested = false;
	state->signingIn = true;
	const auto generation = ++state->generation;
	SignIn(crl::guard(box, [=](QString error, bool first) {
		if (generation != state->generation || !ActiveProvider().subscription()) {
			return;
		}
		state->signingIn = false;
		state->notice = std::move(error);
		if (first && Enabled()) {
			controller->show(Ui::MakeInformBox({
				.text = Value(
					"The assistant uses the limits of your ChatGPT plan. You can check them in ChatGPT settings.",
					"Помощник расходует лимиты вашего тарифа ChatGPT. Посмотреть их можно в настройках ChatGPT."),
				.confirmText = Value("Got it", "Понятно"),
				.title = Value(
					"You’re using your ChatGPT plan",
					"Вы используете свой тариф ChatGPT"),
			}), Ui::LayerOption::KeepOther);
		}
	}), different);
}

void CheckAssistant(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		State *state) {
	if (state->checking) {
		return;
	}
	state->checking = true;
	state->notice = Text("Checking…", "Проверяю…");
	const auto generation = state->generation;
	const auto provider = ActiveProvider().id;
	CheckConnection(box, crl::guard(box, [=](Failure failure) {
		if (generation != state->generation || provider != ActiveProvider().id
			|| !Enabled() || SigningIn()) {
			return;
		}
		state->checking = false;
		if (!failure.code.isEmpty()) {
			const auto code = failure.limit() ? QString() : ErrorCode(failure);
			state->notice = code.isEmpty() ? ErrorText(failure)
				: ErrorText(failure) + '\n' + Text("Code: %1", "Код: %1").arg(code);
			ShowFailure(controller, failure);
		} else {
			state->notice = Text("The assistant is ready", "Помощник готов");
		}
	}));
}

QString ShortEffort() {
	const auto levels = SupportedEfforts();
	const auto level = ranges::contains(levels, Effort()) ? Effort() : DefaultEffort();
	return level.isEmpty() ? Text("Default", "По умолчанию") : LevelName(level);
}

void EditReplyStyle(not_null<Window::SessionController*> controller);
void ShowCommands(not_null<Window::SessionController*> controller);

void FillAccount(
		not_null<Ui::GenericBox*> box,
		not_null<Ui::VerticalLayout*> rows,
		not_null<Window::SessionController*> controller,
		State *state) {
	SyncProvider(state);
	const auto provider = ActiveProvider();
	rows->clear();
	const auto notice = [=] {
		const auto show = AddNotice(rows, true);
		state->notice.value(
		) | rpl::on_next(show, rows->widgetAt(rows->count() - 1)->lifetime());
	};
	AddProviderChoice(rows, controller);
	if (provider.subscription() && SigningIn()) {
		AddParagraph(rows, Text("Complete sign-in in your browser", "Завершите вход в браузере"));
		AddLine(rows, Text("Cancel sign-in", "Отменить вход"), &st::menuIconCancel, CancelSignIn);
		return;
	}
	if (provider.subscription()) {
		if (!SignedIn()) {
			state->models.clear();
			state->catalogRequested = false;
			++state->generation;
		} else if (!Enabled()) {
			AddParagraph(rows, Text("You are signed in, but ChatGPT did not let HQGram answer with this account. Click “Continue with ChatGPT” and confirm access. If the sign-in page does not offer it, connect another service or your own model.",
				"Вход выполнен, но ChatGPT не разрешил HQGram отвечать через этот аккаунт. Нажмите «Продолжить с ChatGPT» и подтвердите доступ. Если страница входа его не предлагает, подключите другой сервис или свою модель."));
		}
		if (!SignedIn() || !Enabled()) {
			const auto signIn = AddMainButton(rows, Text("Continue with ChatGPT", "Продолжить с ChatGPT"),
				[=] { StartSignIn(box, controller, state, false); });
			signIn->setBrushOverride(QBrush(Qt::black));
			signIn->setTextFgOverride(QColor(Qt::white));
			if (SignedIn()) {
				AddLine(rows, Text("Connect another service", "Подключить другой сервис"),
					&st::menuIconBot, [=] { ShowProviders(controller); });
			}
		}
		if (!SignedIn()) {
			if (Returning()) {
				AddLine(rows, Text("Use another ChatGPT account", "Войти в другой аккаунт"),
					&st::menuIconAddAccount, [=] { StartSignIn(box, controller, state, true); });
			}
			notice();
			AddNote(rows, Privacy());
			return;
		}
	}
	if (!Enabled()) {
		state->checking = false;
	}
	if (Enabled()) {
		state->modelName = ModelSlug().isEmpty() ? Text("Choose a model", "Выбрать модель") : ModelSlug();
		for (const auto &model : state->models) {
			if (model.slug == ModelSlug()) {
				state->modelName = model.name;
				break;
			}
		}
		AddLine(rows, Text("Model", "Модель"), &st::menuIconAiPrompt,
			[=] { ChooseModel(box, controller, state); }, state->modelName.current());
		if (!SupportedEfforts().empty()) {
			AddLine(rows, Text("Reasoning", "Размышления"), &st::menuIconHourglass,
				[=] { ShowEffort(controller); }, ShortEffort());
		}
		AddLine(rows, Text("Check connection", "Проверить связь"), &st::menuIconNetwork,
			[=] { CheckAssistant(box, controller, state); }
		)->setObjectName(u"hqAiCheckConnection"_q);
		notice();
		auto about = QStringList{ Disclosure(provider), Cost(provider), ModelNotes() };
		about.removeAll(QString());
		AddNote(rows, about.join(' '));
		if (!state->catalogRequested) {
			state->catalogRequested = true;
			const auto generation = state->generation;
			Models(box, crl::guard(box, [=](std::vector<Model> models, Failure error) {
				if (generation != state->generation || provider.id != ActiveProvider().id
					|| !Enabled() || SigningIn()) {
					return;
				}
				if (!error.code.isEmpty()) {
					state->notice = ErrorText(error);
					return;
				} else if (models.empty()) {
					return;
				}
				state->models = std::move(models);
				const auto selected = ranges::find(state->models, ModelSlug(), &Model::slug);
				const auto &model = selected == state->models.end() ? state->models.front() : *selected;
				state->modelName = model.name;
				if (ModelSlug() != model.slug) {
					SelectModel(box, model.slug);
				} else {
					InvokeQueued(box, [=] { FillAccount(box, rows, controller, state); });
				}
			}));
		}
	} else {
		notice();
		AddGap(rows);
	}

	if (provider.subscription()) {
		AddHeader(rows, Text("ChatGPT account", "Аккаунт ChatGPT"));
		AddLine(rows, { .title = Email(), .icon = &st::menuIconProfile }, [] {}
		)->setAttribute(Qt::WA_TransparentForMouseEvents);
		AddLine(rows, Text("Manage usage", "Управлять расходом"), &st::menuIconStats, OpenUsage);
		AddLine(rows, Text("Use another ChatGPT account", "Войти в другой аккаунт"),
			&st::menuIconAddAccount, [=] { StartSignIn(box, controller, state, true); });
		AddDangerLine(rows, Text("Sign out", "Выйти"), &st::menuIconLeaveAttention, [=] {
			SignOut(crl::guard(box, [=](QString error) { state->notice = std::move(error); }));
		});
		AddGap(rows);
	}
	AddHeader(rows, Text("How it helps", "Как помогает"));
	AddLine(rows, Text("How to reply", "Как мне отвечать"), &st::menuIconEdit,
		[=] { EditReplyStyle(controller); });
	AddLine(rows, Text("Mascot", "Маскот"), &st::menuIconEmoji,
		[=] { ShowMascots(controller); }, MascotName());
	AddLine(rows, Text("My commands", "Свои команды"), &st::menuIconBotCommands,
		[=] { ShowCommands(controller); });
	AddLine(rows, Text("Reset chat permissions", "Сбросить разрешения чатов"),
		&st::menuIconRestore, [=] {
			ResetPermissions();
			controller->showToast(Text("The assistant will ask permission again in every chat",
				"Помощник снова спросит разрешение в каждом чате"));
		});
	AddNote(rows, Privacy());
	AddHeader(rows, Text("Where to show it", "Где показывать"));
	const auto place = [&](QString text, const style::icon &icon, Place value) {
		AddSwitch(rows, text, &icon, Shown(value), [=](bool shown) { SetShown(value, shown); });
	};
	place(Text("Next to the chat folders", "Рядом с папками"), st::menuIconShowInFolder, Place::Side);
	place(Text("In the chat header", "В шапке чата"), st::menuIconShowInChat, Place::Header);
	place(Text("In the message field", "В поле ввода"), st::menuIconChatBubble, Place::Field);
}

void EditReplyStyle(not_null<Window::SessionController*> controller) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(Value("How to reply", "Как мне отвечать"));
		box->setWidth(st::boxWidth);
		const auto field = box->addRow(object_ptr<Ui::InputField>(
			box, st::newGroupDescription, Ui::InputField::Mode::MultiLine,
			Value("For example, keep it brief and formal, no emojis",
				"Например, коротко, на вы, без смайликов")));
		field->setMaxLength(500);
		field->setText(ReplyStyle());
		box->addButton(Value("Save", "Сохранить"), [=] {
			SetReplyStyle(field->getLastText());
			box->closeBox();
		});
		box->addButton(Value("Cancel", "Отмена"), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void EditCommand(
		not_null<Window::SessionController*> controller,
		int index,
		Fn<void()> refresh) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		const auto commands = Commands();
		const auto command = (index >= 0 && index < commands.size())
			? commands[index] : Command();
		box->setTitle(Value("Your command", "Своя команда"));
		box->setWidth(st::boxWideWidth);
		const auto title = box->addRow(object_ptr<Ui::InputField>(
			box, st::defaultInputField, Value("Name", "Название")));
		title->setMaxLength(30);
		title->setText(command.title);
		const auto prompt = box->addRow(object_ptr<Ui::InputField>(
			box, st::newGroupDescription, Ui::InputField::Mode::MultiLine,
			Value("What should the assistant do with the text?", "Что сделать с текстом?")));
		prompt->setMaxLength(1000);
		prompt->setText(command.prompt);
		const auto message = box->addRow(object_ptr<Ui::Checkbox>(
			box, Value("In the message menu", "В меню сообщения"), command.message),
			st::boxRowPadding + QMargins(0, st::boxLittleSkip, 0, st::boxLittleSkip));
		box->addRow(object_ptr<Ui::FlatLabel>(box,
			Value("Otherwise shown in the chat menu with a period choice.",
				"Иначе команда видна в меню чата с выбором периода."), st::hqAiSubText));
		box->addButton(Value("Save", "Сохранить"), [=] {
			InvokeQueued(box, [=] {
				auto updated = Commands();
				const auto entry = Command{ title->getLastText().trimmed(),
					prompt->getLastText().trimmed(), message->checked() };
				if (entry.title.isEmpty() || entry.prompt.isEmpty()) {
					(entry.title.isEmpty() ? title : prompt)->showError();
					return;
				}
				if (index < 0) {
					updated.push_back(entry);
				} else if (index < updated.size()) {
					updated[index] = entry;
				} else {
					return;
				}
				if (WriteCommands(updated)) {
					const auto notify = refresh;
					box->closeBox();
					notify();
				}
			});
		});
		box->addButton(Value("Cancel", "Отмена"), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void ShowCommands(not_null<Window::SessionController*> controller) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(Value("My commands", "Свои команды"));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto refresh = box->lifetime().make_state<Fn<void()>>();
		*refresh = [=] {
			rows->clear();
			const auto commands = Commands();
			const auto change = [=](int index, int direction) {
				auto updated = Commands();
				if (index >= updated.size()) {
					return;
				} else if (!direction) {
					updated.erase(updated.begin() + index);
				} else if (index + direction >= 0 && index + direction < updated.size()) {
					std::swap(updated[index], updated[index + direction]);
				}
				if (WriteCommands(updated)) {
					(*refresh)();
				}
			};
			for (auto index = 0; index != int(commands.size()); ++index) {
				const auto last = (index + 1 == commands.size());
				AddLine(rows, {
					.title = commands[index].title,
					.detail = commands[index].message
						? Text("In the message menu", "В меню сообщения")
						: Text("In the chat menu", "В меню чата"),
					.icon = &st::menuIconBotCommands,
					.action = &st::hqAiLineMenu,
					.actionName = Text("Actions", "Действия"),
					.onAction = [=](not_null<Ui::RpWidget*> button) {
						const auto menu = Ui::CreateChild<Ui::PopupMenu>(
							box.get(), st::popupMenuWithIcons);
						const auto add = [&](QString text, int direction, const style::icon *icon) {
							menu->addAction(text, crl::guard(box, [=] {
								InvokeQueued(box, [=] { change(index, direction); });
							}), icon);
						};
						if (index) {
							add(Text("Move up", "Выше"), -1, &st::menuIconAbove);
						}
						if (!last) {
							add(Text("Move down", "Ниже"), 1, &st::menuIconBelow);
						}
						add(Text("Delete", "Удалить"), 0, &st::menuIconDelete);
						menu->popup(button->mapToGlobal(QPoint(0, button->height())));
					},
				}, [=] { EditCommand(controller, index, crl::guard(box, *refresh)); });
			}
			if (commands.size() < 20) {
				AddLine(rows, Text("Add command", "Добавить команду"), &st::menuIconAdd,
					[=] { EditCommand(controller, -1, crl::guard(box, *refresh)); });
			}
			AddNote(rows, Text("A command is your own request in one tap. It appears in the assistant menu of a chat or a message.",
				"Команда — ваша просьба в одно нажатие. Она появится в меню помощника у чата или у сообщения."));
		};
		(*refresh)();
		box->addButton(Value("Close", "Закрыть"), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void FillSettings(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	box->setTitle(SettingsTitle());
	box->setWidth(st::boxWideWidth);
	const auto state = box->lifetime().make_state<State>();
	const auto rows = AddRows(box);
	FillAccount(box, rows, controller, state);
	rpl::merge(
		Changes(),
		MascotChanges(),
		Lang::GetInstance().updated()
	) | rpl::on_next([=] {
		if (!state->queued) {
			state->queued = true;
			crl::on_main(box, [=] {
				state->queued = false;
				FillAccount(box, rows, controller, state);
			});
		}
	}, box->lifetime());
	box->boxClosing() | rpl::on_next([=] {
		if (state->signingIn) {
			CancelSignIn();
		}
	}, box->lifetime());
	box->addButton(Value("Close", "Закрыть"), [=] { box->closeBox(); });
}

} // namespace

void ShowFailure(
		not_null<Window::SessionController*> controller,
		const Failure &error) {
	if (error.limit() && ActiveProvider().subscription()) {
		controller->show(Ui::MakeConfirmBox({
			.text = Value("ChatGPT usage limit reached", "Лимит ChatGPT исчерпан"),
			.confirmed = [](Fn<void()> close) {
				close();
				OpenUsage();
			},
			.confirmText = Value("Manage usage", "Управлять расходом"),
			.cancelText = Value("Close", "Закрыть"),
		}), Ui::LayerOption::KeepOther);
	} else if (error.refused()) {
		controller->show(Ui::MakeConfirmBox({
			.text = rpl::single(ErrorText(error)
				+ u"\n\n"_q + Text("Code: %1", "Код: %1").arg(ErrorCode(error))),
			.confirmed = crl::guard(controller, [=](Fn<void()> close) {
				close();
				ShowProviders(controller);
			}),
			.confirmText = Value("Connect another service", "Подключить другой сервис"),
			.cancelText = Value("Close", "Закрыть"),
		}), Ui::LayerOption::KeepOther);
	} else {
		controller->showToast(ErrorText(error));
	}
}

rpl::producer<QString> SettingsTitle() {
	return Value("AI assistant", "ИИ-помощник");
}

QString EffortTitle() {
	const auto levels = SupportedEfforts();
	if (levels.empty()) {
		return {};
	}
	const auto choice = Effort();
	if (!choice.isEmpty() && ranges::contains(levels, choice)) {
		return LevelName(choice);
	}
	const auto standard = DefaultEffort();
	return standard.isEmpty() ? Text("Default", "По умолчанию")
		: LevelName(standard);
}

void ShowEffort(not_null<Window::SessionController*> controller) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(Value("Model and reasoning", "Модель и размышления"));
		box->setWidth(st::boxWideWidth);
		const auto state = box->lifetime().make_state<State>();
		const auto rows = AddRows(box);
		state->refresh = [=] {
			SyncProvider(state);
			rows->clear();
			AddProviderChoice(rows, controller);
			if (!Enabled() || SigningIn()) {
				return;
			}
			const auto generation = state->generation;
			const auto provider = ActiveProvider();
			const auto name = ModelSlug().isEmpty()
				? Text("Choose a model", "Выбрать модель") : ModelTitle();
			AddLine(rows, Text("Model", "Модель"), &st::menuIconAiPrompt,
				[=] { ChooseModel(box, controller, state); }, name);
			const auto notes = ModelNotes();
			const auto levels = SupportedEfforts();
			if (!notes.isEmpty()) {
				AddNote(rows, notes);
			} else if (!levels.empty()) {
				AddGap(rows);
			}
			const auto standard = DefaultEffort();
			const auto slug = ModelSlug();
			const auto chosen = ranges::contains(levels, Effort()) ? Effort() : QString();
			const auto choose = [=](const QString &level) {
				return [=] {
					if (generation == state->generation && provider.id == ActiveProvider().id
						&& slug == ModelSlug() && Enabled()) {
						SetEffort(level);
						box->closeBox();
					}
				};
			};
			if (!levels.empty()) {
				AddHeader(rows, Text("Reasoning", "Размышления"));
				if (EffortsGuessed()) {
					AddNote(rows, Text("The server does not say which levels this model has. If the model rejects a level, the answer comes without it.",
						"Сервер не сообщает, какие уровни есть у этой модели. Если модель уровень не примет, ответ придёт без него."));
				}
				if (standard.isEmpty()) {
					AddLine(rows, {
						.title = Text("Default", "По умолчанию"),
						.detail = Text("The model decides", "Как решит сама модель"),
						.radio = chosen.isEmpty(),
					}, choose({}));
				}
			}
			for (const auto &level : levels) {
				const auto isDefault = (level == standard);
				AddLine(rows, {
					.title = LevelName(level) + (isDefault
						? Text(" · default", " · по умолчанию") : QString()),
					.detail = LevelHint(level),
					.radio = chosen.isEmpty() ? isDefault : (level == chosen),
				}, choose(isDefault ? QString() : level));
			}
			if (!state->catalogRequested) {
				state->catalogRequested = true;
				Models(box, crl::guard(box, [=](std::vector<Model> models, Failure error) {
					if (generation == state->generation && provider.id == ActiveProvider().id && Enabled()) {
						state->models = std::move(models);
						if (!error.code.isEmpty()) {
							ShowFailure(controller, error);
						} else {
							InvokeQueued(box, state->refresh);
						}
					}
				}));
			}
		};
		Changes() | rpl::on_next([=] { InvokeQueued(box, state->refresh); }, box->lifetime());
		state->refresh();
		box->addButton(Value("Close", "Закрыть"), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void ShowSettings(not_null<Window::SessionController*> controller) {
	controller->show(Box(FillSettings, controller));
}

} // namespace HqAi
