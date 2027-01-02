#include "ayu/report/hq_report.h"

#include "api/api_common.h"
#include "apiwrap.h"
#include "ayu/hq_lang.h"
#include "core/application.h"
#include "core/file_utilities.h"
#include "data/data_channel.h"
#include "data/data_chat_participant_status.h"
#include "data/data_forum.h"
#include "data/data_forum_topic.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "history/history_item_helpers.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "mtproto/mtproto_response.h"
#include "settings/settings_common.h"
#include "storage/localimageloader.h"
#include "ui/boxes/confirm_box.h"
#include "ui/chat/attach/attach_prepare.h"
#include "ui/layers/generic_box.h"
#include "ui/toast/toast.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "ui/widgets/scroll_area.h"
#include "ui/wrap/padding_wrap.h"
#include "ui/painter.h"
#include "ui/vertical_list.h"
#include "window/window_controller.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_layers.h"
#include "styles/style_menu_icons.h"
#include "styles/style_settings.h"
#include "styles/style_ayu_styles.h"

#include <QtCore/QSaveFile>
#include <QtGui/QClipboard>

namespace HqReport {
namespace {

constexpr auto kTopic = MsgId(15);
constexpr auto kNoticeDuration = crl::time(10000);
const auto kFileName = u"hqgram-report.txt"_q;
const auto kGroup = u"hq_gram_group"_q;

base::weak_ptr<Ui::Toast::Instance> Offer;

QString Text(const char *en, const char *ru) {
	return QString::fromUtf8(Ayu::UseRussian() ? ru : en);
}

struct State {
	QString report;
	rpl::variable<bool> sending = false;
};

void Send(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		State *state,
		const QString &caption) {
	if (state->sending.current() || controller->window().locked()) {
		return;
	}
	state->sending = true;
	const auto weak = base::make_weak(controller);
	const auto valid = [=] {
		return weak && !weak->window().locked() && state->sending.current();
	};
	const auto failed = [=] {
		if (valid()) {
			box->showToast(Text(
				"Could not reach the HQGram group. You can copy the report.",
				"Не удалось открыть группу HQGram. Можно скопировать отчёт."));
		}
		state->sending = false;
	};
	const auto session = &controller->session();
	session->api().request(MTPcontacts_ResolveUsername(
		MTP_flags(0),
		MTP_string(kGroup),
		MTP_string()
	)).done(crl::guard(box, [=](const MTPcontacts_ResolvedPeer &result) {
		if (!valid()) {
			return;
		}
		const auto &data = result.data();
		session->data().processUsers(data.vusers());
		session->data().processChats(data.vchats());
		const auto peer = session->data().peerLoaded(peerFromMTP(data.vpeer()));
		const auto channel = peer ? peer->asChannel() : nullptr;
		if (!channel || !channel->isMegagroup()) {
			failed();
			return;
		}
		if (!channel->amIn()) {
			state->sending = false;
			weak->show(Ui::MakeConfirmBox({
				.text = tr::lng_community_join_sure(
					tr::now, lt_group, tr::bold(channel->name()), tr::marked),
				.confirmed = crl::guard(box, [=](Fn<void()> close) {
					if (weak && !weak->window().locked()) {
						session->api().joinChannel(channel);
					}
					close();
				}),
				.confirmText = tr::lng_profile_join_group(tr::now),
			}));
			return;
		}
		const auto forum = channel->forum();
		if (!forum) {
			failed();
			return;
		}
		forum->requestTopic(kTopic, crl::guard(box, [=] {
			if (!valid()) {
				return;
			}
			const auto topic = channel->forumTopicFor(kTopic);
			if (!topic || !channel->amIn()) {
				failed();
				return;
			}
			if (!Data::CanSend(topic, ChatRestriction::SendFiles)
				|| channel->starsPerMessageChecked()) {
				state->sending = false;
				box->showToast(Text(
					"File sending is unavailable. You can copy the report.",
					"Отправка файла недоступна. Можно скопировать отчёт."));
				return;
			}
			auto files = Ui::PreparedList();
			auto &file = files.files.emplace_back(QString());
			file.displayName = kFileName;
			file.content = state->report.toUtf8();
			file.size = file.content.size();
			file.caption = TextWithTags{ caption };
			const auto error = GetErrorForSending(topic, {
				.text = &file.caption,
				.messagesCount = 1,
			});
			if (error) {
				state->sending = false;
				box->showToast(error.text);
				return;
			}
			const auto action = Api::SendAction::FromOutsideChat(topic, {
				.sendAs = session->user(),
				.skipComposerCleanup = true,
				.skipAiRewrite = true,
			});
			session->api().sendFiles(std::move(files), SendMediaType::File, nullptr, action);
			box->closeBox();
			if (weak) {
				weak->showThread(topic, ShowAtTheEndMsgId);
			}
		}));
	})).fail(crl::guard(box, [=](const MTP::Error &error) {
		if (MTP::IgnoreError(error)) {
			state->sending = false;
		} else {
			failed();
		}
	})).handleFloodErrors().send();
}

void FillBox(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller) {
	const auto state = box->lifetime().make_state<State>();
	const auto rows = box->verticalLayout();
	box->setTitle(rpl::single(Title()));
	box->setWidth(st::boxWideWidth);
	const auto field = box->addRow(object_ptr<Ui::InputField>(
		rows, st::newGroupDescription, Ui::InputField::Mode::MultiLine,
		rpl::single(Text("What happened?", "Что случилось?"))));
	field->setMaxLength(1000);
	box->setFocusCallback([=] { field->setFocusFast(); });
	const auto heading = Text("What will be sent", "Что будет отправлено");
	Ui::AddSubsectionTitle(rows, rpl::single(heading), st::hqReportTitlePadding);
	const auto wrap = box->addRow(
		object_ptr<Ui::RpWidget>(rows), st::boxRowPadding, style::al_justify);
	wrap->resize(wrap->width(), st::hqReportHeight);
	wrap->paintRequest() | rpl::on_next([=] {
		auto p = QPainter(wrap);
		auto hq = PainterHighQualityEnabler(p);
		p.setPen(Qt::NoPen);
		p.setBrush(st::windowBgOver);
		p.drawRoundedRect(wrap->rect(), st::hqReportRadius, st::hqReportRadius);
	}, wrap->lifetime());
	const auto scroll = Ui::CreateChild<Ui::ScrollArea>(wrap, st::boxScroll);
	const auto style = box->lifetime().make_state<style::FlatLabel>(st::hqAiText);
	style->style.font = style->style.font->monospace();
	const auto text = scroll->setOwnedWidget(object_ptr<Ui::PaddingWrap<Ui::FlatLabel>>(
		scroll, object_ptr<Ui::FlatLabel>(scroll, *style), st::hqReportTextPadding));
	const auto preview = text->entity();
	preview->setSelectable(true);
	preview->setBreakEverywhere(true);
	wrap->sizeValue() | rpl::on_next([=](QSize size) {
		scroll->setGeometry(QRect(QPoint(), size));
		text->resizeToWidth(size.width());
	}, wrap->lifetime());
	const auto refresh = [=] {
		state->report = Report(controller);
		preview->setText(state->report);
	};
	refresh();
	rows->add(object_ptr<Ui::FlatLabel>(rows, Text(
		"The report contains no chats, names, phone numbers or keys. "
		"The HQGram group is public. Everyone in it can see the report.",
		"Переписки, имён, номеров и ключей в отчёте нет. "
		"Группа HQGram открытая: отчёт увидят все её участники."), st::boxDividerLabel),
		st::hqReportAboutPadding);
	const auto add = [=](
			QString text,
			const style::icon &icon,
			Fn<void()> callback,
			const style::SettingsButton &st = st::settingsButton) {
		const auto button = Settings::AddButtonWithIcon(
			rows, rpl::single(std::move(text)), st, { &icon });
		button->setClickedCallback(std::move(callback));
		return button;
	};
	add(Text("Copy", "Скопировать"), st::menuIconCopy, [=] {
		QGuiApplication::clipboard()->setText(state->report);
		box->showToast(Text("Report copied", "Отчёт скопирован"));
	});
	const auto save = Text("Save to file", "Сохранить в файл");
	add(save, st::menuIconDownload, [=] {
		FileDialog::GetWritePath(box.get(), save, u"Text (*.txt)"_q, kFileName,
			crl::guard(box, [=](const QString &path) {
				if (path.isEmpty()) {
					return;
				}
				auto file = QSaveFile(path);
				const auto bytes = state->report.toUtf8();
				if (!file.open(QIODevice::WriteOnly)
					|| file.write(bytes) != bytes.size() || !file.commit()) {
					box->showToast(Text("Could not save the file", "Не удалось сохранить файл"));
				}
			}));
	});
	const auto clear = add(Text("Delete crash records", "Удалить записи о сбоях"), st::menuIconDeleteAttention, [=] {
		if (!Clear()) {
			box->showToast(Text("Could not delete records", "Не удалось удалить записи"));
			return;
		}
		refresh();
		box->showToast(Text("Records deleted", "Записи удалены"));
	}, st::settingsAttentionButtonWithIcon);
	const auto send = box->addButton(rpl::single(Text(
		"Send to HQGram group", "Отправить в группу HQGram")), [=] {
		Send(box, controller, state, field->getLastText());
	});
	box->addButton(tr::lng_cancel(), [=] { box->closeBox(); });
	state->sending.changes() | rpl::on_next([=](bool sending) {
		box->showLoading(sending);
		field->setEnabled(!sending);
		clear->setDisabled(sending);
		send->setDisabled(sending);
	}, box->lifetime());
	box->boxClosing() | rpl::on_next([=] {
		state->sending = false;
	}, box->lifetime());
	Core::App().passcodeLockChanges() | rpl::on_next([=](bool locked) {
		if (locked) {
			state->sending = false;
			box->closeBox();
		}
	}, box->lifetime());
}

} // namespace

QString Title() {
	return Text("Report a problem", "Сообщить о проблеме");
}

void Show(not_null<Window::SessionController*> controller) {
	if (!controller->window().locked()) {
		if (const auto offer = Offer.get()) {
			offer->hideAnimated();
		}
		controller->show(Box(FillBox, controller));
	}
}

void Notify(not_null<Window::SessionController*> controller) {
	const auto weak = base::make_weak(controller);
	auto text = tr::marked(Text(
		"HQGram closed unexpectedly last time",
		"HQGram в прошлый раз закрылся с ошибкой"));
	text.append('\n').append(tr::link(Text("Details", "Подробнее"), 1));
	Offer = Ui::Toast::Show(controller->window().widget(), {
		.text = std::move(text),
		.filter = [=](const ClickHandlerPtr &, Qt::MouseButton button) {
			if (weak && button == Qt::LeftButton) {
				Show(weak.get());
			}
			return false;
		},
		.acceptinput = true,
		.duration = kNoticeDuration,
	});
}

} // namespace HqReport
