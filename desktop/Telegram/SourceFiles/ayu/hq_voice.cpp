#include "ayu/hq_voice.h"

#include "ayu/hq_voice_convert.h"
#include "ayu/hq_voice_lang.h"
#include "api/api_common.h"
#include "apiwrap.h"
#include "boxes/send_files_box.h"
#include "chat_helpers/compose/compose_show.h"
#include "data/data_chat_participant_status.h"
#include "data/data_document.h"
#include "data/data_document_media.h"
#include "data/data_file_origin.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_helpers.h"
#include "lang/lang_keys.h"
#include "main/main_session.h"
#include "menu/menu_send.h"
#include "storage/localimageloader.h"
#include "ui/layers/generic_box.h"
#include "ui/widgets/labels.h"
#include "window/window_session_controller.h"
#include "styles/style_layers.h"

#include <QtCore/QDir>
#include <QtCore/QTemporaryFile>

namespace Ayu::Voice {
namespace {

std::shared_ptr<const QString> TemporaryPath(QString path) {
	return std::shared_ptr<const QString>(new QString(std::move(path)),
		[](const QString *path) {
			QFile::remove(*path);
			delete path;
		});
}

Ui::PreparedFile Prepared(Result result) {
	auto file = QTemporaryFile(QDir::tempPath() + u"/hq-voice-XXXXXX.ogg"_q);
	if (!file.open() || file.write(result.bytes) != result.bytes.size()
		|| !file.flush()) {
		return Ui::PreparedFile(QString());
	}
	auto prepared = Ui::PreparedFile(file.fileName());
	prepared.temporaryPath = TemporaryPath(file.fileName());
	file.setAutoRemove(false);
	prepared.displayName = u"voice.ogg"_q;
	prepared.size = result.bytes.size();
	prepared.type = Ui::PreparedFile::Type::Music;
	prepared.sendAsVoice = true;
	prepared.information = std::make_unique<Ui::PreparedFileInformation>();
	prepared.information->filemime = u"audio/ogg"_q;
	prepared.information->media = Ui::PreparedFileInformation::Song{
		.duration = result.duration,
		.isOggOpus = true,
	};
	return prepared;
}

void ProgressBox(
		not_null<Ui::GenericBox*> box,
		Phrase phrase,
		std::shared_ptr<std::atomic<bool>> cancelled) {
	box->addRow(object_ptr<Ui::FlatLabel>(
		box->verticalLayout(),
		rpl::single(Text(phrase)),
		st::boxLabel));
	box->addButton(tr::lng_cancel(), [=] { box->closeBox(); });
	box->boxClosing() | rpl::on_next([=] {
		cancelled->store(true);
	}, box->lifetime());
}

void SendBundle(
		not_null<Window::SessionController*> controller,
		FullMsgId sourceId,
		std::shared_ptr<Ui::PreparedBundle> bundle,
		Api::SendOptions options,
		FullReplyTo reply,
		std::shared_ptr<SendPaymentHelper> payment) {
	const auto item = controller->session().data().message(sourceId);
	if (!item || item->forbidsSaving()) {
		return;
	}
	const auto peer = item->history()->peer;
	const auto show = controller->uiShow();
	if (Data::ShowSendError(show, peer, *bundle, false)) {
		return;
	}
	const auto retry = crl::guard(controller, [=](int approved) {
		auto copy = options;
		copy.starsApproved = approved;
		SendBundle(controller, sourceId, bundle, copy, reply, payment);
	});
	if (!payment->check(show, peer, options, bundle->totalCount, retry)) {
		return;
	}
	auto action = Api::SendAction(item->notificationThread(), options);
	action.replyTo = reply;
	action.clearDraft = false;
	action.options.skipComposerCleanup = true;
	if (!CanSendVoiceTo(action, false)) {
		return;
	}
	for (auto &group : bundle->groups) {
		controller->session().api().sendFiles(
			std::move(group.list),
			SendMediaType::File,
			nullptr,
			action);
	}
}

void ShowPrepared(
		not_null<Window::SessionController*> controller,
		FullMsgId sourceId,
		Ui::PreparedFile prepared) {
	const auto item = controller->session().data().message(sourceId);
	if (!item || item->forbidsSaving()) {
		return;
	}
	auto list = Ui::PreparedList();
	list.files.push_back(std::move(prepared));
	const auto payment = std::make_shared<SendPaymentHelper>();
	controller->lifetime().add([=] { payment->clear(); });
	controller->show(Box<SendFilesBox>(SendFilesBoxDescriptor{
		.show = controller->uiShow(),
		.list = std::move(list),
		.toPeer = item->history()->peer,
		.limits = DefaultLimitsForPeer(item->history()->peer),
		.check = DefaultCheckForPeer(controller, item->history()->peer),
		.sendType = Api::SendType::Normal,
		.sendMenuDetails = [=] { return controller->uiShow()->sendMenuDetails(); },
		.confirmed = crl::guard(controller, [=](
				std::shared_ptr<Ui::PreparedBundle> bundle,
				Api::SendOptions options,
				FullReplyTo reply) {
			SendBundle(controller, sourceId, bundle, options, reply, payment);
		}),
	}));
}

} // namespace

bool CanConvert(const Ui::PreparedFile &file) {
	return !file.archive && file.information
		&& std::holds_alternative<Ui::PreparedFileInformation::Song>(
			file.information->media);
}

void Prepare(
		std::shared_ptr<ChatHelpers::Show> show,
		QString path,
		QByteArray content,
		Fn<void(Ui::PreparedFile)> done,
		std::shared_ptr<const QString> source) {
	const auto cancelled = std::make_shared<std::atomic<bool>>(false);
	const auto progress = show->show(Box(
		ProgressBox,
		Phrase::Converting,
		cancelled));
	const auto weak = progress;
	show->session().lifetime().add([=] { cancelled->store(true); });
	crl::async([=, done = std::move(done)]() mutable {
		auto result = Convert(source ? *source : path, content, *cancelled);
		const auto error = result.error;
		auto prepared = (error == Error::None)
			? Prepared(std::move(result))
			: Ui::PreparedFile(QString());
		crl::on_main([=,
			prepared = std::move(prepared),
			done = std::move(done)]() mutable {
			if (cancelled->load() || !weak) {
				return;
			}
			weak->closeBox();
			if (error == Error::None && !prepared.path.isEmpty()) {
				done(std::move(prepared));
			} else if (error != Error::Cancelled) {
				show->showToast(Text(error == Error::TooLong
					? Phrase::TooLong
					: Phrase::Invalid));
			}
		});
	});
}

void SendReceived(
		not_null<Window::SessionController*> controller,
		not_null<DocumentData*> document,
		not_null<HistoryItem*> item) {
	if (item->history()->peer->isSecretChat() || document->isSecretFile()
		|| !document->isSong() || item->forbidsSaving()) {
		return;
	}
	const auto sourceId = item->fullId();
	const auto show = controller->uiShow();
	const auto ready = crl::guard(controller, [=](Ui::PreparedFile prepared) {
		ShowPrepared(controller, sourceId, std::move(prepared));
	});
	const auto media = document->createMediaView();
	const auto path = document->filepath(true);
	if (!path.isEmpty() || !media->bytes().isEmpty()) {
		Prepare(show, path, media->bytes(), ready);
		return;
	}
	auto download = QTemporaryFile(QDir::tempPath() + u"/hq-voice-source-XXXXXX"_q);
	if (!download.open()) {
		show->showToast(Text(Phrase::Invalid));
		return;
	}
	const auto temporaryPath = TemporaryPath(download.fileName());
	download.setAutoRemove(false);
	download.close();
	const auto cancelled = std::make_shared<std::atomic<bool>>(false);
	const auto progress = show->show(Box(
		ProgressBox,
		Phrase::Downloading,
		cancelled));
	progress->boxClosing() | rpl::on_next([=] {
		if (document->loading()) {
			document->cancel();
		}
	}, progress->lifetime());
	const auto complete = [=] {
		if (cancelled->load()) {
			return;
		}
		if (!media->loaded(true)) {
			if (!document->loading()) {
				progress->closeBox();
				show->showToast(Text(Phrase::Invalid));
			}
			return;
		}
		const auto path = document->filepath(true);
		const auto bytes = media->bytes();
		progress->closeBox();
		Prepare(show, path, bytes, ready, temporaryPath);
	};
	document->session().downloaderTaskFinished() | rpl::on_next(
		complete,
		progress->lifetime());
	document->save(Data::FileOrigin(sourceId), *temporaryPath);
	complete();
}

} // namespace Ayu::Voice
