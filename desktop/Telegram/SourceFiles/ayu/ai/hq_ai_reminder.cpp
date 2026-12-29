#include "ayu/ai/hq_ai_reminder.h"

#include "api/api_common.h"
#include "apiwrap.h"
#include "ayu/ai/hq_ai_account.h"
#include "ayu/ai/hq_ai_messages.h"
#include "ayu/ai/hq_ai_layout.h"
#include "ayu/ai/hq_ai_text.h"
#include "base/invoke_queued.h"
#include "crl/crl_on_main.h"
#include "data/data_premium_limits.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history.h"
#include "main/main_session.h"
#include "ui/boxes/choose_date_time.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"

#include <QtCore/QLocale>

namespace HqAi {

Api::MessageToSend AssistantMessage(
		not_null<History*> history,
		QString text,
		int scheduled) {
	auto options = Api::SendOptions();
	options.scheduled = scheduled;
	options.skipComposerCleanup = true;
	options.skipAiRewrite = true;
	auto action = Api::SendAction(history, options);
	action.clearDraft = false;
	auto message = Api::MessageToSend(action);
	message.textWithTags.text = std::move(text);
	return message;
}

QString ReminderInstructions() {
	const auto now = QDateTime::currentDateTime();
	return Text(
		" Start each item with \"- \". Current local date and time: ",
		" Начинай каждый пункт с «- ». Текущие местные дата и время: ")
		+ now.toString(u"yyyy-MM-dd HH:mm 'UTC'ttt"_q)
		+ Text(". If the messages explicitly give both date and time for a task, "
			"end its bullet with {{YYYY-MM-DDTHH:mm}} in local time. Otherwise omit the marker.",
			". Если в сообщениях названы и дата, и время дела, закончи пункт "
			"меткой {{YYYY-MM-DDTHH:mm}} по местному времени. Иначе метку не добавляй.");
}

namespace {

void ChooseReminderTime(
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		ReminderItem item,
		std::shared_ptr<std::vector<ReminderClaim>> claims,
		int i,
		Fn<bool()> allowed) {
	controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> picker) {
		const auto proposed = item.time > QDateTime::currentDateTime()
			? item.time
			: QDateTime(QDate::currentDate().addDays(1), QTime(9, 0));
		Ui::ChooseDateTimeBox(picker, {
			.title = rpl::single(Text("Remind me", "Напомнить")),
			.submit = rpl::single(Text("Remind me", "Напомнить")),
			.done = [=](TimeId time) {
				const auto text = item.text + '\n' + history->peer->name();
				const auto limit = Data::PremiumLimits(&controller->session())
					.messageLengthCurrent();
				if (text.size() > limit) {
					controller->showToast(Text("This reminder is too long.",
						"Слишком длинное напоминание."));
					return;
				}
				if (!allowed() || !Allowed(history) || !Enabled()) {
					controller->showToast(Text("Messages have changed. Start again.",
						"Сообщения изменились. Начните заново."));
					return;
				}
				if (time <= QDateTime::currentSecsSinceEpoch() || !(*claims)[i].take()) {
					return;
				}
				const auto self = controller->session().data().history(
					controller->session().user());
				auto message = AssistantMessage(self, text, time);
				InvokeQueued(picker, [=] { picker->closeBox(); });
				controller->session().api().sendMessage(std::move(message),
					std::nullopt, crl::guard(controller, [=](bool sent) {
						const auto locale = QLocale(Ayu::UseRussian() ? "ru_RU" : "en_US");
						controller->showToast(sent
							? Text("I'll remind you on ", "Напомню ")
								+ locale.toString(QDateTime::fromSecsSinceEpoch(time),
									Text("d MMMM 'at' HH:mm", "d MMMM 'в' HH:mm"))
							: Text("Could not set a reminder.", "Не удалось сохранить напоминание."));
					}));
			},
			.time = TimeId(proposed.toSecsSinceEpoch()),
		});
	}), Ui::LayerOption::KeepOther);
}

} // namespace

void AddReminder(
		not_null<Ui::VerticalLayout*> content,
		not_null<Window::SessionController*> controller,
		not_null<History*> history,
		const QString &answer,
		Fn<bool()> allowed) {
	const auto items = ReminderItems(answer, QDateTime::currentDateTime());
	if (items.empty()) {
		return;
	}
	const auto claims = std::make_shared<std::vector<ReminderClaim>>(items.size());
	AddMainButton(content, Text("Remind me", "Напомнить"), [=] {
		InvokeQueued(content, [=] {
			controller->show(Box<Ui::GenericBox>([=](not_null<Ui::GenericBox*> box) {
				box->setTitle(rpl::single(Text("Remind me", "Напомнить")));
				box->setWidth(st::boxWideWidth);
				const auto rows = AddRows(box);
				for (auto i = 0; i != int(items.size()); ++i) {
					const auto item = items[i];
					const auto choice = AddLine(rows, item.text, &st::menuIconSchedule, [=] {
						if (!allowed() || !Allowed(history) || !Enabled()) {
							controller->showToast(Text("Messages have changed. Start again.",
								"Сообщения изменились. Начните заново."));
							return;
						}
						if ((*claims)[i].sent) {
							return;
						}
						ChooseReminderTime(controller, history, item, claims, i, allowed);
					});
					choice->setEnabled(!(*claims)[i].sent);
				}
				box->addButton(rpl::single(Text("Close", "Закрыть")), [=] { box->closeBox(); });
			}), Ui::LayerOption::KeepOther);
		});
	});
}

} // namespace HqAi
