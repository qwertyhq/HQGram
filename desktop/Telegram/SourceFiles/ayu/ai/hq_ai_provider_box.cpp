#include "ayu/ai/hq_ai_provider_box.h"

#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_client.h"
#include "ayu/ai/hq_ai_endpoints.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_provider.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/invoke_queued.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/checkbox.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/fields/password_input.h"
#include "ui/widgets/labels.h"
#include "ui/wrap/vertical_layout.h"
#include "window/window_session_controller.h"
#include "styles/style_ayu_styles.h"
#include "styles/style_boxes.h"
#include "styles/style_layers.h"
#include "styles/style_menu_icons.h"

#include <algorithm>

#include <QtCore/QPointer>

namespace HqAi {
namespace {

struct Screen {
	Ui::VerticalLayout *rows = nullptr;
	bool checking = false;
	QPointer<QObject> checkContext;
	QString checkingId;
	QString notice;
};

void StopCheck(Screen *state) {
	state->checking = false;
	state->notice.clear();
	const auto context = state->checkContext.data();
	state->checkContext = nullptr;
	delete context;
}

bool Failed(const Failure &error) {
	return error.status >= 400 || !error.code.isEmpty() || !error.accessError.isEmpty();
}

void Fill(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	Screen *state);

void Check(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		Screen *state) {
	if (state->checking) {
		return;
	}
	const auto active = ActiveProvider();
	const auto context = new QObject(box);
	state->checkContext = context;
	state->checkingId = active.id;
	state->checking = true;
	state->notice = Text("Loading models…", "Загружаю модели…");
	Fill(box, controller, state);
	Models(context, crl::guard(context, [=](std::vector<Model> models, Failure failure) {
		if (ActiveProvider().id != active.id) {
			state->checking = false;
			context->deleteLater();
			state->notice.clear();
			Fill(box, controller, state);
			return;
		}
		if (Failed(failure) || models.empty()) {
			state->checking = false;
			context->deleteLater();
			state->notice = models.empty() && !Failed(failure)
				? Text("No models found. Load a model on the server and try again.",
					"Модели не найдены. Загрузите модель на сервере и повторите проверку.")
				: Text("Could not load models. Check the address, key and provider account.",
					"Не получилось получить модели. Проверьте адрес, ключ и счёт провайдера.");
			Fill(box, controller, state);
			return;
		}
		const auto exists = std::any_of(models.begin(), models.end(), [](const Model &model) {
			return model.slug == ModelSlug();
		});
		SelectModel(box, exists ? ModelSlug() : models.front().slug);
		const auto model = ModelSlug();
		state->notice = Text("Checking a short answer and a test tool…",
			"Проверяю короткий ответ и пробный инструмент…");
		Fill(box, controller, state);
		CheckConnection(context, crl::guard(context, [=](Failure error) {
			state->checking = false;
			context->deleteLater();
			if (ActiveProvider().id != active.id || ModelSlug() != model) {
				state->notice.clear();
			} else if (Failed(error)) {
				state->notice = Text("The test did not complete. Try another model or check the provider.",
					"Проверка не завершилась. Выберите другую модель или проверьте провайдера.");
			} else {
				state->notice = Text("Connection checked · %1 models", "Связь проверена · моделей: %1")
					.arg(models.size());
			}
			Fill(box, controller, state);
		}));
	}));
}

void Connect(
		not_null<Window::SessionController*> controller,
		Provider provider,
		Fn<void()> changed) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(provider.name.isEmpty()
			? Text("Other address", "Другой адрес") : provider.name));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto custom = provider.id.isEmpty();
		const auto field = [&](const QString &hint) {
			return rows->add(object_ptr<Ui::InputField>(rows, st::defaultInputField,
				rpl::single(hint)), st::hqAiFieldPadding, style::al_justify);
		};
		auto name = static_cast<Ui::InputField*>(nullptr);
		auto address = static_cast<Ui::InputField*>(nullptr);
		if (custom) {
			name = field(Text("Name", "Название"));
			name->setMaxLength(80);
			address = field(Text("API base address, including /v1", "Адрес API, включая /v1"));
			address->setInputMethodHints(Qt::ImhUrlCharactersOnly
				| Qt::ImhNoAutoUppercase | Qt::ImhNoPredictiveText);
		} else {
			AddParagraph(rows, provider.base.toDisplayString());
		}
		auto key = static_cast<Ui::PasswordInput*>(nullptr);
		if (!provider.local) {
			const auto wrap = rows->add(object_ptr<Ui::RpWidget>(rows),
				st::hqAiFieldPadding, style::al_justify);
			key = Ui::CreateChild<Ui::PasswordInput>(wrap, st::defaultInputField,
				rpl::single(Text("API key", "Ключ API")));
			key->heightValue() | rpl::on_next([=](int height) {
				wrap->resize(wrap->width(), height);
			}, key->lifetime());
			wrap->widthValue() | rpl::on_next([=](int width) {
				key->resize(width, key->height());
			}, key->lifetime());
			key->setInputMethodHints(Qt::ImhSensitiveData | Qt::ImhNoPredictiveText
				| Qt::ImhNoAutoUppercase | Qt::ImhLatinOnly);
		}
		auto notes = QStringList();
		if (!provider.local) {
			notes.push_back(Text("The key is stored securely. It will only be shown masked after connecting.",
				"Ключ хранится защищённо. После подключения он будет виден только в скрытом виде."));
		}
		if (!custom && !Cost(provider).isEmpty()) {
			notes.push_back(Cost(provider));
		}
		if (!notes.isEmpty()) {
			AddNote(rows, notes.join(' '));
		}
		const auto disclosure = AddParagraph(rows, custom
			? Text("Your requests and the messages, photos and files you allow will go to this address. Check who operates it before connecting.",
				"Ваши просьбы и разрешённые сообщения, фото и файлы уйдут на этот адрес. Перед подключением проверьте, кому он принадлежит.")
			: Disclosure(provider));
		const auto consent = rows->add(object_ptr<Ui::Checkbox>(rows,
			rpl::single(Text("I agree to send data to this provider", "Согласен передавать данные этому провайдеру")),
			false, st::defaultBoxCheckbox), st::hqAiParagraphPadding, style::al_justify);
		consent->setAllowTextLines(0);
		if (address) {
			address->changes() | rpl::on_next([=] {
				consent->setChecked(false);
				auto destination = provider;
				destination.id = u"custom"_q;
				destination.base = QUrl(address->getTextWithTags().text.trimmed());
				disclosure->setText(Disclosure(destination) + '\n'
					+ Text("Your requests and any messages, photos or files you allow are sent here.",
						"Сюда передаются ваши просьбы и разрешённые сообщения, фото или файлы."));
			}, box->lifetime());
		}
		const auto submit = AddMainButton(rows, Text("Connect and check", "Подключить и проверить"), [=] {
			if (!consent->checked()) {
				return;
			}
			auto value = provider;
			if (custom) {
				value.name = name->getTextWithTags().text.trimmed();
				value.base = QUrl(address->getTextWithTags().text.trimmed());
				auto path = value.base.path();
				while (path.endsWith('/')) {
					path.chop(1);
				}
				value.base.setPath(path.isEmpty() ? u"/v1"_q : path);
				if (value.name.isEmpty()) {
					name->setFocus();
					return;
				}
				value.id = u"custom-"_q + QString::fromLatin1(value.base.toEncoded()
					.toBase64(QByteArray::Base64UrlEncoding | QByteArray::OmitTrailingEquals));
			}
			if (!ValidBase(value.base)) {
				disclosure->setText(Text("Use HTTPS, or HTTP to a device in your private network. Enter a base API address without a query or password.",
					"Используйте HTTPS или HTTP к устройству в своей сети. Укажите базовый адрес API без параметров и пароля."));
				return;
			}
			auto secret = key ? key->getLastText().trimmed().toUtf8() : QByteArray();
			if (key && secret.isEmpty()) {
				key->setFocus();
				return;
			}
			const auto connected = ConnectProvider(value, secret);
			secret.fill('\0');
			if (!connected) {
				disclosure->setText(Text("Could not save this provider. Try again.",
					"Не удалось сохранить провайдера. Повторите попытку."));
				return;
			}
			if (key) {
				key->setText(QString());
			}
			const auto notify = changed;
			box->closeBox();
			notify();
		});
		submit->setObjectName(u"assistant-provider-connect"_q);
		consent->checkedValue() | rpl::on_next([=](bool enabled) {
			submit->setEnabled(enabled);
			submit->setBrushOverride(enabled
				? std::optional<QBrush>() : QBrush(st::windowBgOver->c));
			submit->setTextFgOverride(enabled
				? std::optional<QColor>() : st::windowSubTextFg->c);
		}, box->lifetime());
		box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void ShowLocal(
		not_null<Window::SessionController*> controller,
		Fn<void()> changed) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Local model", "Локальная модель")));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		const auto status = AddParagraph(rows, Text("Looking for Ollama and LM Studio on this computer…",
			"Ищу Ollama и LM Studio на этом компьютере…"));
		const auto choices = rows->add(object_ptr<Ui::VerticalLayout>(rows));
		DetectLocal(box, crl::guard(box, [=](std::vector<Provider> found) {
			status->setText(found.empty()
				? Text("No local server found. Install and start Ollama or LM Studio, then load a model there. Models are not downloaded here.",
					"Локальный сервер не найден. Установите и запустите Ollama или LM Studio, затем загрузите там модель. Здесь модели не скачиваются.")
				: Text("Choose a server. Its downloaded models will be loaded after connecting.",
					"Выберите сервер. После подключения появятся загруженные в нём модели."));
			for (const auto &provider : found) {
				AddLine(choices, provider.name, &st::menuIconDevices, [=] {
					Connect(controller, provider, crl::guard(box, [=] {
						const auto notify = changed;
						box->closeBox();
						notify();
					}));
				});
			}
		}));
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

void Remove(
		not_null<Window::SessionController*> controller,
		Provider provider,
		Fn<void()> changed) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Disconnect %1?", "Отключить %1?").arg(provider.name)));
		box->setWidth(st::boxWideWidth);
		const auto rows = AddRows(box);
		AddParagraph(rows, Text("The saved key will be erased.", "Сохранённый ключ будет удалён."));
		const auto erase = rows->add(object_ptr<Ui::Checkbox>(rows,
			rpl::single(Text("Also delete conversations with this provider", "Также удалить разговоры с этим провайдером")),
			false, st::defaultBoxCheckbox), st::hqAiParagraphPadding, style::al_justify);
		erase->setAllowTextLines(0);
		box->addButton(rpl::single(Text("Disconnect", "Отключить")), [=] {
			const auto accepted = RemoveProvider(provider.id, erase->checked());
			if (!accepted) {
				controller->showToast(Text("Could not disconnect the provider.", "Не удалось отключить провайдера."));
				return;
			}
			const auto notify = changed;
			box->closeBox();
			notify();
		}, st::attentionBoxButton);
		box->addButton(rpl::single(Text("Cancel", "Отмена")), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

QString Abilities(const Provider &provider) {
	auto can = QStringList();
	auto cannot = QStringList();
	const auto add = [&](bool able, QString name) {
		(able ? can : cannot).push_back(name);
	};
	add(provider.tools, Text("tools", "инструменты"));
	add(provider.images, Text("images", "картинки"));
	add(provider.files, Text("files", "файлы"));
	if (!EffortsGuessed()) {
		add(!SupportedEfforts().empty(), Text("reasoning", "размышления"));
	}
	auto result = QStringList();
	if (!can.isEmpty()) {
		result.push_back(Text("Works with: %1.", "Умеет: %1.").arg(can.join(u", "_q)));
	}
	if (!cannot.isEmpty()) {
		result.push_back(Text("Does not support: %1.", "Не умеет: %1.").arg(cannot.join(u", "_q)));
	}
	if (!provider.tools) {
		result.push_back(Text("Summaries, replies and commands work; in the assistant chat it only sees what you attach.",
			"Пересказ, ответ и команды работают, а в чате помощник видит только прикреплённое."));
	}
	if (provider.local) {
		const auto context = provider.context > 0 ? provider.context : 8000;
		result.push_back(Text("Context: %1 tokens.", "Контекст: %1 токенов.").arg(context));
		if (context < 16000) {
			result.push_back(Text("Long chats will not fit. Increase the context size in Ollama or LM Studio settings.",
				"Длинные чаты не поместятся. Увеличьте размер контекста в настройках Ollama или LM Studio."));
		}
	}
	return result.join(' ');
}

void Fill(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		Screen *state) {
	const auto rows = state->rows;
	rows->clear();
	const auto active = ActiveProvider();
	const auto refresh = crl::guard(box, [=] {
		state->notice.clear();
		Fill(box, controller, state);
	});
	const auto connected = crl::guard(box, [=] {
		StopCheck(state);
		Check(box, controller, state);
	});
	AddLine(rows, {
		.title = Text("ChatGPT (subscription)", "ChatGPT (подписка)"),
		.detail = SignedIn() ? Email()
			: Text("Sign in to use your plan", "Войдите, чтобы пользоваться подпиской"),
		.radio = active.subscription(),
	}, [=] {
		StopCheck(state);
		if (SelectProvider({})) {
			state->notice.clear();
		}
		if (!SignedIn()) {
			box->closeBox();
			return;
		}
		Fill(box, controller, state);
	});
	for (const auto &provider : Providers()) {
		auto detail = provider.base.toDisplayString();
		if (!provider.maskedKey.isEmpty()) {
			detail += '\n' + provider.maskedKey;
		}
		AddLine(rows, {
			.title = provider.name,
			.detail = detail,
			.radio = (active.id == provider.id),
			.action = &st::menuIconDelete,
			.actionName = Text("Disconnect %1", "Отключить %1").arg(provider.name),
			.onAction = [=](not_null<Ui::RpWidget*>) {
				StopCheck(state);
				Remove(controller, provider, refresh);
			},
		}, [=] {
			StopCheck(state);
			if (!SelectProvider(provider.id)) {
				controller->showToast(Text("Could not select the provider.", "Не удалось выбрать провайдера."));
			}
			refresh();
		});
	}
	const auto ready = !active.subscription() || SignedIn();
	if (ready) {
		const auto checked = AddLine(rows, Text("Check connection", "Проверить связь"),
			&st::menuIconNetwork, [=] { Check(box, controller, state); });
		checked->setObjectName(u"assistant-provider-check"_q);
		checked->setEnabled(!state->checking);
	}
	if (!state->notice.isEmpty()) {
		AddDetail(rows, state->notice);
	}
	auto about = QStringList{ Disclosure(active), Cost(active),
		ready ? Abilities(active) : QString() };
	about.removeAll(QString());
	AddNote(rows, about.join(' '));
	if (active.id == u"openrouter"_q) {
		const auto privacy = AddSwitch(rows,
			Text("Allow providers to collect data", "Разрешить провайдерам сбор данных"),
			nullptr, active.allowDataCollection, [=](bool enabled) {
				if (ActiveProvider().id == active.id) {
					SetDataCollection(enabled);
				}
			});
		privacy->setEnabled(!state->checking);
		AddNote(rows, Text("Off by default: providers are told not to keep your requests.",
			"По умолчанию выключено: провайдерам передаётся запрет хранить ваши просьбы."));
	}
	AddHeader(rows, Text("Connect", "Подключить"));
	AddLine(rows, Text("By API key", "По ключу"), &st::menuIconPermissions, [=] {
		controller->show(Box([=](not_null<Ui::GenericBox*> choice) {
			choice->setTitle(rpl::single(Text("By API key", "По ключу")));
			choice->setWidth(st::boxWideWidth);
			const auto list = AddRows(choice);
			const auto add = [&](QString title, Provider provider) {
				AddLine(list, title, nullptr, [=] {
					Connect(controller, provider, crl::guard(choice, [=] {
						const auto notify = connected;
						choice->closeBox();
						notify();
					}));
				});
			};
			for (const auto &provider : ProviderPresets()) {
				if (!provider.local) {
					add(provider.name, provider);
				}
			}
			add(Text("Other address", "Другой адрес"), {});
			choice->addButton(rpl::single(Text("Close", "Закрыть")), [=] { choice->closeBox(); });
		}), Ui::LayerOption::KeepOther);
	});
	AddLine(rows, Text("Local model", "Локальная модель"), &st::menuIconDevices,
		[=] { ShowLocal(controller, connected); });
}

} // namespace

void ShowProviders(not_null<Window::SessionController*> controller) {
	controller->show(Box([=](not_null<Ui::GenericBox*> box) {
		box->setTitle(rpl::single(Text("Answer provider", "Чем отвечает")));
		box->setWidth(st::boxWideWidth);
		const auto state = box->lifetime().make_state<Screen>();
		state->rows = AddRows(box);
		Fill(box, controller, state);
		Changes() | rpl::on_next([=] {
			InvokeQueued(box, [=] {
				if (state->checking && ActiveProvider().id != state->checkingId) {
					StopCheck(state);
				}
				Fill(box, controller, state);
			});
		}, box->lifetime());
		box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
	}), Ui::LayerOption::KeepOther);
}

} // namespace HqAi
