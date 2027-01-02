#include "ayu/ui/boxes/hq_archive_search_box.h"

#include "ayu/features/archive/hq_archive_search.h"
#include "ayu/features/archive/hq_archive_policy.h"
#include "ayu/features/archive/hq_archive_budget.h"
#include "ayu/hq_search_lang.h"
#include "ayu/hq_locked_export.h"
#include "ayu/hq_locked_export_lang.h"
#include "ayu/utils/telegram_helpers.h"
#include "base/weak_ptr.h"
#include "core/file_utilities.h"
#include "data/data_channel.h"
#include "data/data_chat.h"
#include "data/data_session.h"
#include "data/data_user.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "ui/boxes/calendar_box.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/buttons.h"
#include "ui/widgets/fields/input_field.h"
#include "ui/widgets/labels.h"
#include "window/window_session_controller.h"

#include "styles/style_boxes.h"
#include "styles/style_layers.h"
#include "styles/style_settings.h"

#include <QtCore/QDateTime>
#include <QtCore/QDir>
#include <QtCore/QFileInfo>
#include <QtCore/QLocale>

namespace Ayu::Archive {
namespace {

constexpr auto kPageSize = 50;

struct SearchState {
	SearchQuery query;
	Ui::InputField *field = nullptr;
	Ui::VerticalLayout *rows = nullptr;
	Ui::SettingsButton *more = nullptr;
	rpl::variable<QString> sender;
	rpl::variable<QString> date;
	rpl::variable<QString> status;
	QDate chosenDate;
	int generation = 0;
	int shown = 0;
};

void RunSearch(
	not_null<Ui::GenericBox*> box,
	not_null<Window::SessionController*> controller,
	not_null<SearchState*> state,
	bool append);

QString SenderName(not_null<Main::Session*> session, ID id) {
	const auto &data = session->data();
	auto names = QStringList();
	if (const auto user = data.userLoaded(UserId(id))) {
		names.push_back(user->name());
	}
	if (const auto channel = data.channelLoaded(ChannelId(id))) {
		names.push_back(channel->name());
	}
	if (const auto chat = data.chatLoaded(ChatId(id))) {
		names.push_back(chat->name());
	}
	const auto number = QString::number(id);
	return (names.size() != 1 || names.front().isEmpty())
		? number
		: names.front() + u" ("_q + number + u")"_q;
}

PeerData *DialogPeer(not_null<Main::Session*> session, ID id) {
	const auto &data = session->data();
	if (id > 0) {
		return data.userLoaded(UserId(id));
	}
	const auto channel = data.channelLoaded(ChannelId(-id));
	const auto chat = data.chatLoaded(ChatId(-id));
	if (channel && chat) {
		return nullptr;
	} else if (channel) {
		return channel;
	}
	return chat;
}

QString DialogName(not_null<Main::Session*> session, ID id) {
	const auto peer = DialogPeer(session, id);
	return peer ? peer->name() : QString::number(id);
}

QString SentDate(int date) {
	return QLocale().toString(
		QDateTime::fromSecsSinceEpoch(date),
		QLocale::ShortFormat);
}

void FillLocalCopy(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		const SearchRow &row) {
	if (AyuLock::ArchiveClosed(&controller->session(), row.dialogId)) {
		box->addRow(object_ptr<Ui::FlatLabel>(
			box, AyuLock::SkippedMessages(1), st::boxLabel));
		box->addButton(tr::lng_close(), [=] { box->closeBox(); });
		return;
	}
	Cleared(&controller->session()) | rpl::on_next([=] {
		box->hide();
		box->closeBox();
	}, box->lifetime());
	AyuLock::Changes(&controller->session()) | rpl::on_next([=] {
		if (AyuLock::ArchiveClosed(&controller->session(), row.dialogId)) {
			box->hide();
			box->closeBox();
		}
	}, box->lifetime());
	box->setTitle(ArchiveTextValue(row.edited
		? ArchivePhrase::Revision
		: ArchivePhrase::LocalCopy));
	box->setWidth(st::boxWideWidth);
	box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		SenderName(&controller->session(), row.senderId)
			+ u"\n"_q + DialogName(&controller->session(), row.dialogId)
			+ u"\n"_q + SentDate(row.date),
		st::boxLabel));
	const auto label = AttachmentLabel(row.documentType, row.mediaPath);
	const auto text = box->addRow(object_ptr<Ui::FlatLabel>(
		box,
		label.isEmpty() ? row.text : label + u"\n"_q + row.text,
		st::boxLabel));
	text->setSelectable(true);
	const auto userId = controller->session().userId().bare & PeerId::kChatTypeMask;
	const auto root = u"./tdata/hq-archive/%1"_q.arg(userId);
	const auto attachment = Budget::Resolve(root, row.mediaPath);
	if (!attachment.isEmpty()) {
		box->addButton(tr::lng_context_save_file(), [=] {
			SaveAttachment(box, controller, row.dialogId, row.mediaPath);
		});
	}
	if (const auto peer = DialogPeer(&controller->session(), row.dialogId)) {
		box->addButton(ArchiveTextValue(ArchivePhrase::OpenMessage), [=] {
			if (AyuLock::ArchiveClosed(&controller->session(), row.dialogId)) {
				return;
			}
			box->closeBox();
			controller->showPeerHistory(
				peer,
				Window::SectionShow::Way::Forward,
				MsgId(row.messageId));
		});
	}
	box->addButton(tr::lng_close(), [=] { box->closeBox(); });
}

void RenderResults(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<SearchState*> state,
		SearchResult result,
		bool append) {
	if (!append) {
		state->rows->clear();
		state->more = nullptr;
		state->shown = 0;
	}
	if (!result.error.isEmpty()) {
		state->status = ArchiveText(ArchivePhrase::Failed);
		if (state->more) {
			state->more->setDisabled(false);
		}
		return;
	}
	if (const auto more = base::take(state->more)) {
		more->deleteLater();
	}
	for (const auto &row : result.rows) {
		const auto label = AttachmentLabel(row.documentType, row.mediaPath);
		const auto title = SenderName(&controller->session(), row.senderId)
			+ (state->query.dialogId ? QString()
				: u" · "_q + DialogName(&controller->session(), row.dialogId))
			+ u" · "_q + SentDate(row.date)
			+ (row.edited ? u" · "_q + ArchiveText(ArchivePhrase::Revision) : QString())
			+ u"\n"_q + (label.isEmpty() ? QString() : label + u" "_q)
			+ row.text.simplified().left(160);
		const auto button = state->rows->add(object_ptr<Ui::SettingsButton>(
			state->rows,
			rpl::single(title)));
		button->setAllowTextLines(3);
		button->setClickedCallback([=] {
			controller->show(Box<Ui::GenericBox>(FillLocalCopy, controller, row));
		});
	}
	state->shown += int(result.rows.size());
	state->status = result.skipped
		? AyuLock::SkippedMessages(result.skipped)
		: state->shown ? QString() : ArchiveText(ArchivePhrase::NoResults);
	if (result.rows.size() == kPageSize) {
		const auto more = state->rows->add(object_ptr<Ui::SettingsButton>(
			state->rows,
			ArchiveTextValue(ArchivePhrase::More)));
		state->more = more;
		more->setClickedCallback([=] {
			more->setDisabled(true);
			RunSearch(box, controller, state, true);
		});
	}
}

void RunSearch(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<SearchState*> state,
		bool append) {
	const auto text = state->field->getLastText().trimmed();
	append = append && text == state->query.text;
	state->query.text = text;
	state->query.offset = append ? state->shown : 0;
	state->query.visibility = AyuLock::ArchiveVisibility(&controller->session());
	if (!append) {
		state->rows->clear();
		state->more = nullptr;
		state->shown = 0;
	}
	state->status = ArchiveText(ArchivePhrase::Searching);
	const auto query = state->query;
	const auto generation = ++state->generation;
	const auto weak = base::make_weak(box);
	crl::async([=] {
		auto result = Search(u"./tdata/ayudata.db"_q, query);
		crl::on_main([=, result = std::move(result)]() mutable {
			if (weak && generation == state->generation) {
				RenderResults(box, controller, state, std::move(result), append);
			}
		});
	});
}

void FillSenders(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		const std::vector<ID> &ids,
		Fn<void(ID)> chosen) {
	Cleared(&controller->session()) | rpl::on_next([=] {
		box->hide();
		box->closeBox();
	}, box->lifetime());
	AyuLock::Changes(&controller->session()) | rpl::on_next([=] {
		box->hide();
		box->closeBox();
	}, box->lifetime());
	box->setTitle(ArchiveTextValue(ArchivePhrase::Sender));
	struct State {
		std::vector<ID> ids;
		size_t next = 0;
		Fn<void()> append;
	};
	const auto state = box->lifetime().make_state<State>();
	state->ids = ids;
	const auto add = [=](ID id, const QString &name) {
		const auto button = box->addRow(object_ptr<Ui::SettingsButton>(
			box,
			rpl::single(name)));
		button->setClickedCallback([=] {
			chosen(id);
			box->closeBox();
		});
	};
	add(0, ArchiveText(ArchivePhrase::AllSenders));
	state->append = [=] {
		const auto end = std::min(state->ids.size(), state->next + kPageSize);
		while (state->next < end) {
			if (const auto id = state->ids[state->next++]) {
				add(id, SenderName(&controller->session(), id));
			}
		}
		if (end < state->ids.size()) {
			const auto more = box->addRow(object_ptr<Ui::SettingsButton>(
				box,
				ArchiveTextValue(ArchivePhrase::More)));
			more->setClickedCallback([=] {
				more->deleteLater();
				state->append();
			});
		}
	};
	state->append();
	box->addButton(tr::lng_close(), [=] { box->closeBox(); });
}

void ChooseSender(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		not_null<SearchState*> state) {
	auto query = state->query;
	query.visibility = AyuLock::ArchiveVisibility(&controller->session());
	const auto generation = state->generation;
	const auto weak = base::make_weak(box);
	crl::async([=] {
		auto result = Senders(u"./tdata/ayudata.db"_q,
			query.userId, query.dialogId, query.visibility);
		crl::on_main([=, result = std::move(result)] {
			if (!weak || generation != state->generation) {
				return;
			} else if (!result.error.isEmpty()) {
				state->status = ArchiveText(ArchivePhrase::Failed);
				return;
			}
			controller->show(Box<Ui::GenericBox>(
				FillSenders,
				controller,
				result.ids,
				crl::guard(box, [=](ID id) {
					state->query.senderId = id;
					state->sender = id
						? SenderName(&controller->session(), id)
						: ArchiveText(ArchivePhrase::AllSenders);
					RunSearch(box, controller, state, false);
				})));
		});
	});
}

void FillSearch(
		not_null<Ui::GenericBox*> box,
		not_null<Window::SessionController*> controller,
		PeerData *peer) {
	box->setTitle(ArchiveTextValue(peer
		? ArchivePhrase::SearchChat
		: ArchivePhrase::Search));
	box->setWidth(st::boxWideWidth);
	const auto state = box->lifetime().make_state<SearchState>();
	state->query.userId = ID(controller->session().userId().bare & PeerId::kChatTypeMask);
	state->query.dialogId = peer ? getDialogIdFromPeer(peer) : 0;
	state->query.limit = kPageSize;
	state->field = box->addRow(object_ptr<Ui::InputField>(
		box,
		st::defaultInputField,
		ArchiveTextValue(ArchivePhrase::Text)));
	state->sender = ArchiveText(ArchivePhrase::AllSenders);
	state->date = ArchiveText(ArchivePhrase::AnyDate);
	const auto sender = box->addRow(object_ptr<Ui::SettingsButton>(
		box,
		state->sender.value()));
	sender->setClickedCallback([=] { ChooseSender(box, controller, state); });
	const auto date = box->addRow(object_ptr<Ui::SettingsButton>(
		box,
		state->date.value()));
	date->setClickedCallback([=] {
		const auto chosen = state->chosenDate.isValid()
			? state->chosenDate
			: QDate::currentDate();
		controller->show(Box<Ui::CalendarBox>(Ui::CalendarBoxArgs{
			.month = chosen,
			.highlighted = chosen,
			.callback = crl::guard(box, [=](QDate day, Fn<void()> close) {
				state->chosenDate = day;
				state->query.dateFrom = day.startOfDay().toSecsSinceEpoch();
				state->query.dateTill = day.addDays(1).startOfDay().toSecsSinceEpoch();
				state->date = QLocale().toString(day, QLocale::ShortFormat);
				close();
				RunSearch(box, controller, state, false);
			}),
		}));
	});
	const auto reset = box->addRow(object_ptr<Ui::SettingsButton>(
		box,
		ArchiveTextValue(ArchivePhrase::ResetDate)));
	reset->setClickedCallback([=] {
		state->chosenDate = QDate();
		state->query.dateFrom = state->query.dateTill = 0;
		state->date = ArchiveText(ArchivePhrase::AnyDate);
		RunSearch(box, controller, state, false);
	});
	box->addRow(object_ptr<Ui::FlatLabel>(box, state->status.value(), st::boxLabel));
	state->rows = box->addRow(object_ptr<Ui::VerticalLayout>(box));
	box->addButton(ArchiveTextValue(ArchivePhrase::Search), [=] {
		RunSearch(box, controller, state, false);
	});
	box->addButton(tr::lng_close(), [=] { box->closeBox(); });
	state->field->submits() | rpl::on_next([=] {
		RunSearch(box, controller, state, false);
	}, box->lifetime());
	Cleared(&controller->session()) | rpl::on_next([=] {
		box->hide();
		box->closeBox();
	}, box->lifetime());
	AyuLock::Changes(&controller->session()) | rpl::on_next([=] {
		state->query.senderId = 0;
		state->sender = ArchiveText(ArchivePhrase::AllSenders);
		RunSearch(box, controller, state, false);
	}, box->lifetime());
	box->setFocusCallback([=] { state->field->setFocus(); });
	RunSearch(box, controller, state, false);
}

} // namespace

QString AttachmentLabel(int type, const QString &path) {
	const auto file = QFileInfo(path);
	if (type == int(ArchiveMedia::Photo) || file.fileName().startsWith(u"hq-p"_q)) {
		return tr::lng_in_dlg_photo(tr::now);
	} else if (type == int(ArchiveMedia::Video)
		|| (!type && (file.suffix() == u"mp4"_q || file.suffix() == u"mov"_q))) {
		return tr::lng_in_dlg_video(tr::now);
	}
	return (type || !path.isEmpty()) ? tr::lng_in_dlg_file(tr::now) : QString();
}

void SaveAttachment(
		not_null<QWidget*> parent,
		not_null<Window::SessionController*> controller,
		ID dialogId,
		const QString &path) {
	const auto session = &controller->session();
	if (AyuLock::ArchiveClosed(session, dialogId)) {
		return;
	}
	const auto userId = session->userId().bare & PeerId::kChatTypeMask;
	const auto root = u"./tdata/hq-archive/%1"_q.arg(userId);
	const auto source = Budget::Resolve(root, path);
	if (source.isEmpty()) {
		controller->showToast(tr::lng_attach_failed(tr::now));
		return;
	}
	const auto weak = base::make_weak(controller);
	FileDialog::GetWritePath(
		parent.get(),
		tr::lng_save_file(tr::now),
		FileDialog::AllFilesFilter(),
		QFileInfo(source).fileName(),
		crl::guard(parent, [=](const QString &target) {
			if (!weak || target.isEmpty() || AyuLock::ArchiveClosed(session, dialogId)) {
				return;
			}
			QueueTask([=] {
				const auto folder = QFileInfo(target).absoluteDir().canonicalPath();
				const auto archive = QDir(u"./tdata"_q).canonicalPath();
				const auto ok = !archive.isEmpty() && !folder.isEmpty()
					&& folder != archive && !folder.startsWith(archive + '/')
					&& Budget::Resolve(root, path) == source
					&& Budget::Copy(source, target, {}, true);
				crl::on_main(weak, [=] {
					if (!ok) {
						controller->showToast(tr::lng_attach_failed(tr::now));
					} else if (!AyuLock::ArchiveClosed(session, dialogId)) {
						File::ShowInFolder(target);
					}
				});
			});
		}));
}

void ShowSearch(
		not_null<Window::SessionController*> controller,
		PeerData *peer) {
	if (!peer || !peer->isSecretChat()) {
		controller->show(Box<Ui::GenericBox>(FillSearch, controller, peer));
	}
}

} // namespace Ayu::Archive
