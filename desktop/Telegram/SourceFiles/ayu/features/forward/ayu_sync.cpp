// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#include "ayu/features/forward/ayu_sync.h"

#include "api/api_common.h"
#include "api/api_sending.h"
#include "apiwrap.h"
#include "ayu/ayu_settings.h"
#include "ayu/utils/telegram_helpers.h"
#include "base/base_file_utilities.h"
#include "base/unixtime.h"
#include "core/application.h"
#include "core/core_settings.h"
#include "core/file_utilities.h"
#include "data/data_channel.h"
#include "data/data_document.h"
#include "data/data_file_origin.h"
#include "data/data_peer.h"
#include "data/data_photo.h"
#include "data/data_photo_media.h"
#include "data/data_session.h"
#include "history/history.h"
#include "history/history_item.h"
#include "history/history_item_helpers.h"
#include "iv/iv_rich_page.h"
#include "main/main_session.h"
#include "storage/localimageloader.h"

#include <algorithm>
#include <atomic>
#include <mutex>
#include <utility>

namespace AyuSync {
namespace {

constexpr auto kDocumentDownloadTimeout = std::chrono::minutes(15);
constexpr auto kDownloadWaitStep = std::chrono::milliseconds(100);
constexpr auto kSendTimeout = 5 * 60 * crl::time(1000);

enum class DownloadWaitResult {
	Completed,
	Cancelled,
	TimedOut,
};

struct ActiveDocumentDownload {
	QString path;
	QString readyPath;
	TimedCountDownLatch done{ 1 };
	rpl::lifetime lifetime;
	int consumers = 1;
	bool allowSizeFallback = false;
};

struct DocumentDownloadRegistration {
	std::shared_ptr<ActiveDocumentDownload> state;
	bool owner = false;
};

using ActiveDocumentDownloads = base::flat_map<
	DocumentData*,
	std::shared_ptr<ActiveDocumentDownload>>;

[[nodiscard]] std::mutex &DocumentDownloadsMutex() {
	static auto result = std::mutex();
	return result;
}

[[nodiscard]] ActiveDocumentDownloads &DocumentDownloads() {
	static auto result = ActiveDocumentDownloads();
	return result;
}

[[nodiscard]] DocumentDownloadRegistration RegisterDocumentDownload(
		not_null<DocumentData*> document) {
	const auto lock = std::lock_guard(DocumentDownloadsMutex());
	auto &active = DocumentDownloads();
	const auto i = active.find(document);
	if (i != active.end()) {
		++i->second->consumers;
		return { i->second, false };
	}
	auto state = std::make_shared<ActiveDocumentDownload>();
	active.emplace(document, state);
	return { std::move(state), true };
}

void FinishDocumentDownload(
		DocumentData *document,
		const std::shared_ptr<ActiveDocumentDownload> &state) {
	{
		const auto lock = std::lock_guard(DocumentDownloadsMutex());
		auto &active = DocumentDownloads();
		const auto i = active.find(document);
		if (i != active.end() && i->second == state) {
			active.erase(i);
		}
	}
	state->done.countDown();
}

void ReleaseDocumentDownloadConsumer(
		DocumentData *document,
		const std::shared_ptr<ActiveDocumentDownload> &state) {
	auto released = false;
	{
		const auto lock = std::lock_guard(DocumentDownloadsMutex());
		Expects(state->consumers > 0);
		--state->consumers;
		if (state->consumers == 0) {
			auto &active = DocumentDownloads();
			const auto i = active.find(document);
			if (i != active.end() && i->second == state) {
				active.erase(i);
				released = true;
			}
		}
	}
	if (released) {
		state->done.countDown();
	}
}

DownloadWaitResult WaitForDownload(
		const base::weak_ptr<Main::Session> &session,
		TimedCountDownLatch &done,
		std::chrono::milliseconds timeout,
		const Fn<bool()> &cancelled) {
	const auto deadline = std::chrono::steady_clock::now() + timeout;
	while (true) {
		if (done.await(std::chrono::milliseconds(0))) {
			return DownloadWaitResult::Completed;
		}
		if (session.empty() || (cancelled && cancelled())) {
			return DownloadWaitResult::Cancelled;
		}
		const auto remaining = std::chrono::duration_cast<
			std::chrono::milliseconds>(
			deadline - std::chrono::steady_clock::now());
		if (remaining <= std::chrono::milliseconds(0)) {
			return DownloadWaitResult::TimedOut;
		}
		if (done.await(std::min(
				remaining,
				kDownloadWaitStep))) {
			return DownloadWaitResult::Completed;
		}
	}
}

[[nodiscard]] bool SameFilePath(const QString &left, const QString &right) {
	const auto leftInfo = QFileInfo(left);
	const auto rightInfo = QFileInfo(right);
	const auto leftCanonical = leftInfo.canonicalFilePath();
	const auto rightCanonical = rightInfo.canonicalFilePath();
	if (!leftCanonical.isEmpty() && !rightCanonical.isEmpty()) {
		return leftCanonical == rightCanonical;
	}
#ifdef Q_OS_WIN
	return leftInfo.absoluteFilePath().compare(
		rightInfo.absoluteFilePath(),
		Qt::CaseInsensitive) == 0;
#else // Q_OS_WIN
	return leftInfo.absoluteFilePath() == rightInfo.absoluteFilePath();
#endif // !Q_OS_WIN
}

[[nodiscard]] bool FileHasExactSize(const QString &path, int64 expectedSize) {
	const auto info = QFileInfo(path);
	return !path.isEmpty()
		&& info.isFile()
		&& info.size() == expectedSize;
}

[[nodiscard]] bool DocumentReady(
		not_null<DocumentData*> document,
		const QString &path) {
	const auto loaded = document->filepath(true);
	return !path.isEmpty()
		&& !loaded.isEmpty()
		&& SameFilePath(path, loaded)
		&& FileHasExactSize(path, document->size);
}

void CompleteDocumentDownload(
		not_null<DocumentData*> document,
		const std::shared_ptr<ActiveDocumentDownload> &state) {
	if (document->loading()) {
		return;
	}
	const auto released = state->done.await(std::chrono::milliseconds(0));
	const auto ready = state->allowSizeFallback
		? FileHasExactSize(state->path, document->size)
		: (document->status != FileDownloadFailed
			&& !document->cancelled()
			&& DocumentReady(document, state->path));
	if (!ready) {
		QFile::remove(state->path);
		state->path.clear();
	} else if (!released) {
		state->readyPath = state->path;
	}
	state->lifetime.destroy();
	if (!released) {
		FinishDocumentDownload(document, state);
	}
}

[[nodiscard]] QString GeneratedDocumentName(
		not_null<DocumentData*> document,
		const QString &prefix,
		const QString &extension) {
	return prefix
		+ QString::number(document->getDC())
		+ u"_"_q
		+ QString::number(document->id)
		+ extension;
}

[[nodiscard]] QString DocumentFileName(not_null<DocumentData*> document) {
	if (!document->filename().isEmpty()) {
		return base::FileNameFromUserString(document->filename());
	}
	if (document->isVoiceMessage()) {
		return GeneratedDocumentName(document, u"audio_"_q, u".ogg"_q);
	}
	if (document->isVideoMessage()) {
		return GeneratedDocumentName(document, u"round_"_q, u".mp4"_q);
	}
	if (document->isGifv()) {
		return GeneratedDocumentName(document, u"gif_"_q, u".gif"_q);
	}
	if (document->isVideoFile()) {
		return GeneratedDocumentName(document, u"video_"_q, u".mp4"_q);
	}
	return {};
}

// The ghost mode sets its short delay right before sending, so the one that was
// set before the media was loaded is dropped. The time chosen by the user stays
// if it has not passed, a repeated message has to stay scheduled anyway.
void RefreshScheduled(
		not_null<Main::Session*> session,
		Api::SendOptions &options) {
	const auto now = base::unixtime::now();
	const auto ghost = AyuSettings::ghost(session).isUseScheduledMessages();
	if (options.scheduled && options.scheduleRepeatPeriod) {
		options.scheduled = std::max(options.scheduled, now + 12);
	} else if (options.scheduled < now + (ghost ? 30 : 10)) {
		options.scheduled = 0;
	}
}

// Runs 'send' on the main thread and waits till the message it creates is sent
// or fails. The timeout counts from the last progress of uploads, so that the
// next message never overtakes a large file.
void SendAndWait(
		const base::weak_ptr<Main::Session> &session,
		not_null<History*> history,
		const Fn<bool()> &cancelled,
		Fn<void(not_null<Main::Session*>, Fn<void()>)> send) {
	const auto latch = std::make_shared<TimedCountDownLatch>(1);
	const auto lifetime = std::make_shared<rpl::lifetime>();
	const auto active = std::make_shared<std::atomic<crl::time>>(crl::now());
	const auto started = withSession(session, [&](
			not_null<Main::Session*> strong) {
		const auto owner = &strong->data();
		const auto from = owner->nextLocalMessageId();
		const auto mine = [=](not_null<const HistoryItem*> item) {
			return (item->history() == history)
				&& IsClientMsgId(item->id)
				&& (item->id > from);
		};
		const auto done = [=] { latch->countDown(); };

		owner->itemIdChanged(
		) | rpl::filter([=](const Data::Session::IdChange &update) {
			return (update.newId.peer == history->peer->id)
				&& (update.oldId > from);
		}) | rpl::on_next([=] {
			done();
		}, *lifetime);

		owner->itemDataChanges(
		) | rpl::filter([=](not_null<HistoryItem*> item) {
			return mine(item) && item->hasFailed();
		}) | rpl::on_next([=] {
			done();
		}, *lifetime);

		owner->itemRemoved(
		) | rpl::filter([=](not_null<const HistoryItem*> item) {
			return mine(item);
		}) | rpl::on_next([=] {
			done();
		}, *lifetime);

		rpl::merge(
			strong->uploader().photoFailed(),
			strong->uploader().documentFailed()
		) | rpl::filter([=](const FullMsgId &id) {
			return (id.peer == history->peer->id) && (id.msg > from);
		}) | rpl::on_next([=] {
			done();
		}, *lifetime);

		rpl::merge(
			strong->uploader().photoProgress(),
			strong->uploader().documentProgress()
		) | rpl::on_next([=] {
			active->store(crl::now());
		}, *lifetime);

		send(strong, done);
	});
	while (started
		&& !latch->await(kDownloadWaitStep)
		&& !session.empty()
		&& !(cancelled && cancelled())
		&& (crl::now() - active->load() < kSendTimeout)) {
	}
	crl::on_main([=] {
		lifetime->destroy();
	});
}

} // namespace

bool withSession(
		const base::weak_ptr<Main::Session> &session,
		Fn<void(not_null<Main::Session*>)> callback) {
	auto result = false;
	crl::on_main_sync([&] {
		if (const auto strong = session.get()) {
			callback(strong);
			result = true;
		}
	});
	return result;
}

QString pathForSave(not_null<Main::Session*> session) {
	auto path = Core::App().settings().downloadPath();
	if (path.isEmpty()) {
		return File::DefaultDownloadPath(session);
	}
	if (path == FileDialog::Tmp()) {
		return session->local().tempDirectory();
	}
	return path;
}

QString documentFileName(not_null<DocumentData*> document) {
	return DocumentFileName(document);
}

QString filePath(not_null<Main::Session*> session, not_null<PhotoData*> photo) {
	const auto directory = pathForSave(session);
	if (directory.isEmpty()) {
		return {};
	}
	const auto filename = QString::number(photo->getDC())
		+ u"_"_q
		+ QString::number(photo->id)
		+ u".jpg"_q;
	return QDir(directory).filePath(filename);
}

qint64 fileSize(const QString &path) {
	if (path.isEmpty()) {
		return 0;
	}
	const auto info = QFileInfo(path);
	return info.exists() ? info.size() : 0;
}

LoadedPaths loadMedia(
		const base::weak_ptr<Main::Session> &session,
		const std::vector<MediaToLoad> &media,
		const Fn<bool()> &cancelled) {
	auto result = LoadedPaths();
	for (const auto &entry : media) {
		if (cancelled && cancelled()) {
			break;
		}
		auto path = QString();
		if (const auto data = entry.document) {
			path = loadDocumentSync(
				session,
				data,
				entry.origin,
				cancelled);
		} else if (const auto photo = entry.photo) {
			path = loadPhotoSync(
				session,
				photo,
				entry.origin,
				cancelled);
		}
		if (!path.isEmpty()) {
			result.emplace(entry.origin, path);
		}
	}
	return result;
}

QString loadDocumentSync(
		const base::weak_ptr<Main::Session> &session,
		not_null<DocumentData*> data,
		Data::FileOrigin origin,
		const Fn<bool()> &cancelled) {
	// const auto application = QCoreApplication::instance();
	// Expects(QThread::currentThread() != application->thread());

	if (cancelled && cancelled()) {
		return {};
	}
	const auto registration = RegisterDocumentDownload(data);
	const auto releaseConsumer = gsl::finally([&] {
		ReleaseDocumentDownloadConsumer(data, registration.state);
	});
	auto path = QString();
	auto directory = QString();
	auto filename = QString();
	auto expectedSize = int64(0);
	const auto alive = withSession(session, [&](
			not_null<Main::Session*> strong) {
		expectedSize = data->size;
		if (registration.owner) {
			path = data->filepath(true);
			directory = pathForSave(strong);
			filename = DocumentFileName(data);
		}
	});
	if (!registration.owner) {
		if (!alive) {
			return {};
		}
		const auto waitResult = WaitForDownload(
				session,
				registration.state->done,
				kDocumentDownloadTimeout,
				cancelled);
		if (waitResult != DownloadWaitResult::Completed) {
			return {};
		}
		path = registration.state->readyPath;
		return FileHasExactSize(path, expectedSize) ? path : QString();
	}
	auto registrationActive = true;
	auto reserved = false;
	const auto cleanup = gsl::finally([&] {
		if (!registrationActive) {
			return;
		}
		if (reserved) {
			QFile::remove(registration.state->path);
		}
		registration.state->path.clear();
		FinishDocumentDownload(data, registration.state);
	});
	if (!alive) {
		return {};
	}
	if (FileHasExactSize(path, expectedSize)) {
		registration.state->path = path;
		registration.state->readyPath = path;
		registrationActive = false;
		FinishDocumentDownload(data, registration.state);
		return path;
	}
	if (directory.isEmpty() || filename.isEmpty()) {
		return {};
	}
	while (true) {
		path = filedialogNextFilename(filename, QString(), directory);
		if (path.isEmpty()) {
			return {};
		}
		if (!QDir().mkpath(QFileInfo(path).absolutePath())) {
			return {};
		}
		auto reservation = QFile(path);
		if (reservation.open(QIODevice::WriteOnly | QIODevice::NewOnly)) {
			reservation.close();
			reserved = true;
			break;
		}
		if (!QFile::exists(path)) {
			return {};
		}
	}
	registration.state->path = path;
	if (cancelled && cancelled()) {
		return {};
	}

	const auto state = registration.state;
	const auto documentId = data->id;
	const auto started = withSession(session, [=](
			not_null<Main::Session*> strong) {
		data->save(origin, path);
		state->allowSizeFallback = !data->loading();
		if (!data->loading()) {
			CompleteDocumentDownload(data, state);
			return;
		}

		strong->data().documentLoadProgress(
		) | rpl::filter([=](not_null<DocumentData*> changed) {
			return changed->id == documentId
				&& !changed->loading();
		}) | rpl::on_next([=](not_null<DocumentData*> changed) {
			CompleteDocumentDownload(changed, state);
		}, state->lifetime);
	});
	if (!started) {
		return {};
	}
	registrationActive = false;
	const auto waitResult = WaitForDownload(
			session,
			registration.state->done,
			kDocumentDownloadTimeout,
			cancelled);
	if (waitResult != DownloadWaitResult::Completed) {
		return {};
	}
	path = registration.state->readyPath;
	return FileHasExactSize(path, expectedSize) ? path : QString();
}

void forwardMessagesSync(
		const base::weak_ptr<Main::Session> &session,
		const std::vector<FullMsgId> &ids,
		const ApiWrap::SendAction &action,
		Data::ForwardOptions options,
		const Fn<bool()> &cancelled) {
	auto latch = std::make_shared<TimedCountDownLatch>(1);

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		auto items = HistoryItemsList();
		items.reserve(ids.size());
		for (const auto &id : ids) {
			if (const auto item = strong->data().message(id)) {
				items.push_back(item);
			}
		}
		if (items.empty()) {
			latch->countDown();
			return;
		}
		strong->api().forwardMessages(
			Data::ResolvedForwardDraft(std::move(items), options),
			action,
			[=] { latch->countDown(); });
	});

	WaitForDownload(session, *latch, std::chrono::minutes(1), cancelled);
}

QString loadPhotoSync(
		const base::weak_ptr<Main::Session> &session,
		not_null<PhotoData*> photo,
		Data::FileOrigin origin,
		const Fn<bool()> &cancelled) {
	auto path = QString();
	auto expectedSize = int64(0);
	const auto alive = withSession(session, [&](
			not_null<Main::Session*> strong) {
		path = filePath(strong, photo);
		expectedSize = photo->imageByteSize(Data::PhotoSize::Large);
	});
	if (!alive || path.isEmpty()) {
		return {};
	} else if (expectedSize > 0 && fileSize(path) == expectedSize) {
		return path;
	} else if (!QDir().mkpath(QFileInfo(path).absolutePath())) {
		return {};
	}

	auto latch = std::make_shared<TimedCountDownLatch>(1);
	auto lifetime = std::make_shared<rpl::lifetime>();

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		const auto view = photo->createMediaView();
		if (!view) {
			latch->countDown();
			return;
		}
		view->wanted(Data::PhotoSize::Large, origin);

		const auto saveToFiles = [=] {
			view->saveToFile(path);
		};

		if (view->loaded()) {
			saveToFiles();
			latch->countDown();
			return;
		}

		strong->downloaderTaskFinished(
		) | rpl::filter([=] {
			return view->loaded();
		}) | rpl::on_next([=] {
			saveToFiles();
			latch->countDown();
		}, *lifetime);
	});

	WaitForDownload(session, *latch, std::chrono::minutes(5), cancelled);
	crl::on_main([lifetime = base::take(lifetime)] {
		lifetime->destroy();
	});
	const auto size = fileSize(path);
	return (size > 0 && size >= expectedSize) ? path : QString();
}

void sendMessageSync(
		const base::weak_ptr<Main::Session> &session,
		Api::MessageToSend &&message,
		const Fn<bool()> &cancelled) {
	const auto history = message.action.history;
	SendAndWait(session, history, cancelled, [&](
			not_null<Main::Session*> strong,
			Fn<void()> done) {
		// we cannot send events to objects
		// owned by a different thread
		// because sendMessage updates UI too

		RefreshScheduled(strong, message.action.options);
		strong->api().sendMessage(std::move(message), std::nullopt, [=](bool) {
			done();
		});
	});
}

void sendDocumentSync(
		const base::weak_ptr<Main::Session> &session,
		Ui::PreparedGroup &group,
		SendMediaType type,
		const Api::SendAction &action,
		const Fn<bool()> &cancelled) {
	auto groupId = std::make_shared<SendingAlbum>();
	groupId->groupId = base::RandomValue<uint64>();

	SendAndWait(session, action.history, cancelled, [&](
			not_null<Main::Session*> strong,
			Fn<void()>) {
		const auto size = group.list.files.size();
		auto sending = action;
		RefreshScheduled(strong, sending.options);
		strong->api().sendFiles(
			std::move(group.list),
			type,
			size > 1 ? groupId : nullptr,
			sending);
	});
}

void sendStickerSync(
		const base::weak_ptr<Main::Session> &session,
		Api::MessageToSend &&message,
		not_null<DocumentData*> document,
		const Fn<bool()> &cancelled) {
	const auto history = message.action.history;
	SendAndWait(session, history, cancelled, [&](
			not_null<Main::Session*> strong,
			Fn<void()>) {
		RefreshScheduled(strong, message.action.options);
		Api::SendExistingDocument(std::move(message), document, std::nullopt);
	});
}

void sendVoiceSync(
		const base::weak_ptr<Main::Session> &session,
		const QByteArray &data,
		int64_t duration,
		bool video,
		Api::MessageToSend &&message,
		const Fn<bool()> &cancelled) {
	auto action = message.action;

	SendAndWait(session, action.history, cancelled, [&](
			not_null<Main::Session*> strong,
			Fn<void()>) {
		RefreshScheduled(strong, action.options);
		const auto to = FileLoadTo(
			action.history->peer->id,
			action.options,
			action.replyTo,
			action.replaceMediaOf);
		strong->api().fileLoader()->addTask(
			std::make_unique<FileLoadTask>(FileLoadTask::VoiceArgs{
				.session = strong,
				.voice = data,
				.duration = duration,
				.waveform = QVector<signed char>(),
				.video = video,
				.to = to,
				.caption = message.textWithTags,
			}));
	});
}

namespace {

[[nodiscard]] MTPInputMedia UploadedInputMedia(
		const std::shared_ptr<FilePrepareResult> &prepared,
		const Api::RemoteFileInfo &info) {
	if (prepared->type == SendMediaType::Photo) {
		return MTP_inputMediaUploadedPhoto(
			MTP_flags(0),
			info.file,
			MTP_vector<MTPInputDocument>(),
			MTP_int(0),
			MTPInputDocument());
	}

	auto attributes = QVector<MTPDocumentAttribute>();
	prepared->document.match([&](const MTPDdocument &data) {
		attributes = data.vattributes().v;
	}, [](const auto &) {
	});
	if (attributes.isEmpty()) {
		attributes.push_back(
			MTP_documentAttributeFilename(MTP_string(prepared->filename)));
	}

	using Flag = MTPDinputMediaUploadedDocument::Flag;
	auto flags = MTPDinputMediaUploadedDocument::Flags();
	if (prepared->forceFile) {
		flags |= Flag::f_force_file;
	}
	if (info.thumb) {
		flags |= Flag::f_thumb;
	}
	return MTP_inputMediaUploadedDocument(
		MTP_flags(flags),
		info.file,
		info.thumb.value_or(MTPInputFile()),
		MTP_string(prepared->filemime),
		MTP_vector<MTPDocumentAttribute>(std::move(attributes)),
		MTP_vector<MTPInputDocument>(),
		MTPInputPhoto(),
		MTP_int(0),
		MTP_int(0));
}

} // namespace

UploadedFile uploadFileSync(
		const base::weak_ptr<Main::Session> &session,
		not_null<History*> history,
		const QString &path,
		SendMediaType type,
		bool forceFile,
		const QString &displayName,
		const Fn<bool()> &cancelled) {
	if (path.isEmpty() || !QFile::exists(path)) {
		return {};
	}

	auto task = std::unique_ptr<FileLoadTask>();
	const auto alive = withSession(session, [&](
			not_null<Main::Session*> strong) {
		task = std::make_unique<FileLoadTask>(FileLoadTask::Args{
			.session = strong,
			.filepath = path,
			.type = type,
			.to = FileLoadTo(
				history->peer->id,
				Api::SendOptions(),
				FullReplyTo(),
				MsgId()),
			.forceFile = forceFile,
			.sendLargePhotos = (type == SendMediaType::Photo),
			.displayName = displayName,
		});
	});
	if (!alive) {
		return {};
	}
	task->process({.generateGoodThumbnail = false});

	const auto prepared = task->peekResult();
	if (!prepared) {
		return {};
	}

	const auto info = std::make_shared<std::optional<Api::RemoteFileInfo>>();
	auto uploadLatch = std::make_shared<TimedCountDownLatch>(1);
	auto lifetime = std::make_shared<rpl::lifetime>();

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		const auto uploadId = FullMsgId(
			history->peer->id,
			strong->data().nextLocalMessageId());
		const auto ready = [=](const Storage::UploadedMedia &data) {
			if (data.fullId != uploadId) {
				return;
			}
			*info = data.info;
			uploadLatch->countDown();
		};
		const auto failed = [=](const FullMsgId &id) {
			if (id == uploadId) {
				uploadLatch->countDown();
			}
		};

		strong->uploader().photoReady() | rpl::on_next(ready, *lifetime);
		strong->uploader().documentReady() | rpl::on_next(ready, *lifetime);
		strong->uploader().photoFailed() | rpl::on_next(failed, *lifetime);
		strong->uploader().documentFailed() | rpl::on_next(failed, *lifetime);

		strong->uploader().upload(uploadId, prepared);
	});

	const auto uploadFinished = (WaitForDownload(
		session,
		*uploadLatch,
		std::chrono::minutes(30),
		cancelled) == DownloadWaitResult::Completed);
	crl::on_main([lifetime = base::take(lifetime)] {
		lifetime->destroy();
	});

	if (!uploadFinished || !info->has_value()) {
		return {};
	}

	const auto result = std::make_shared<UploadedFile>();
	auto mediaLatch = std::make_shared<TimedCountDownLatch>(1);

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		strong->api().request(MTPmessages_UploadMedia(
			MTP_flags(0),
			MTPstring(),
			history->peer->input(),
			UploadedInputMedia(prepared, **info)
		)).done([=](const MTPMessageMedia &media) {
			media.match([&](const MTPDmessageMediaPhoto &data) {
				const auto photo = data.vphoto();
				if (photo && photo->type() == mtpc_photo) {
					result->photo = strong->data().processPhoto(*photo);
				}
			}, [&](const MTPDmessageMediaDocument &data) {
				const auto document = data.vdocument();
				if (document && document->type() == mtpc_document) {
					result->document = strong->data().processDocument(
						*document);
				}
			}, [](const auto &) {
			});
			mediaLatch->countDown();
		}).fail([=](const MTP::Error &) {
			mediaLatch->countDown();
		}).send();
	});

	const auto mediaFinished = (WaitForDownload(
		session,
		*mediaLatch,
		std::chrono::minutes(5),
		cancelled) == DownloadWaitResult::Completed);

	return mediaFinished ? *result : UploadedFile();
}

std::shared_ptr<const Iv::RichPage> loadFullRichPageSync(
		const base::weak_ptr<Main::Session> &session,
		FullMsgId itemId,
		const Fn<bool()> &cancelled) {
	const auto resolved = std::make_shared<
		std::shared_ptr<const Iv::RichPage>>();
	auto latch = std::make_shared<TimedCountDownLatch>(1);

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		const auto item = strong->data().message(itemId);
		if (!item) {
			latch->countDown();
			return;
		}
		if (const auto full = item->fullRichPage()) {
			*resolved = full;
			latch->countDown();
			return;
		}

		const auto page = item->richPage();
		if (!page) {
			latch->countDown();
			return;
		}
		if (!page->part || item->isLocal() || item->isDeleted()) {
			*resolved = page;
			latch->countDown();
			return;
		}

		const auto peer = item->history()->peer;

		strong->api().request(MTPmessages_GetRichMessage(
			peer->input(),
			MTP_int(itemId.msg)
		)).done([=](const MTPmessages_Messages &result) {
			auto full = std::shared_ptr<const Iv::RichPage>();
			const auto process = [&](const auto &data) {
				strong->data().processUsers(data.vusers());
				strong->data().processChats(data.vchats());
				peer->processTopics(data.vtopics());
				for (const auto &message : data.vmessages().v) {
					if (message.type() != mtpc_message) {
						continue;
					}
					const auto &fields = message.c_message();
					if (MsgId(fields.vid().v) != itemId.msg) {
						continue;
					}
					if (const auto richMessage = fields.vrich_message()) {
						full = Iv::ParseRichPage(strong, *richMessage);
					}
					break;
				}
			};
			result.match([](const MTPDmessages_messagesNotModified &) {
			}, [&](const MTPDmessages_channelMessages &data) {
				process(data);
				if (const auto channel = peer->asChannel()) {
					channel->ptsReceived(data.vpts().v);
				}
			}, [&](const auto &data) {
				process(data);
			});
			if (full) {
				if (const auto current = strong->data().message(itemId)) {
					current->setFullRichPage(full);
				}
				*resolved = full;
			}
			latch->countDown();
		}).fail([=](const MTP::Error &) {
			latch->countDown();
		}).send();
	});

	const auto finished = (WaitForDownload(
		session,
		*latch,
		std::chrono::minutes(1),
		cancelled) == DownloadWaitResult::Completed);

	return finished ? *resolved : nullptr;
}

bool sendRichMessageSync(
		const base::weak_ptr<Main::Session> &session,
		const MTPInputRichMessage &richMessage,
		const Api::SendAction &action,
		const Fn<bool()> &cancelled) {
	const auto sent = std::make_shared<bool>(false);
	auto latch = std::make_shared<TimedCountDownLatch>(1);

	crl::on_main([=] {
		const auto strong = session.get();
		if (!strong) {
			return;
		}
		auto sending = action;
		sending.options.suggest = {};
		sending.options.effectId = 0;
		StripEphemeralReply(sending);
		RefreshScheduled(strong, sending.options);
		applyGhostScheduling(strong, sending.options);

		const auto peer = sending.history->peer;
		const auto starsPaid = std::min(
			peer->starsPerMessageChecked(),
			sending.options.starsApproved);

		using Flag = MTPmessages_SendMessage::Flag;
		auto sendFlags = MTPmessages_SendMessage::Flags(0)
			| Flag::f_rich_message;
		if (sending.replyTo) {
			sendFlags |= Flag::f_reply_to;
		}
		if (ShouldSendSilent(peer, sending.options)) {
			sendFlags |= Flag::f_silent;
		}
		if (sending.options.scheduled) {
			sendFlags |= Flag::f_schedule_date;
			if (sending.options.scheduleRepeatPeriod) {
				sendFlags |= Flag::f_schedule_repeat_period;
			}
		}
		if (sending.options.sendAs) {
			sendFlags |= Flag::f_send_as;
		}
		if (starsPaid) {
			sendFlags |= Flag::f_allow_paid_stars;
		}

		strong->api().request(MTPmessages_SendMessage(
			MTP_flags(sendFlags),
			peer->input(),
			sending.mtpReplyTo(),
			MTP_string(QString()),
			MTP_long(base::RandomValue<uint64>()),
			MTPReplyMarkup(),
			MTPVector<MTPMessageEntity>(),
			MTP_int(sending.options.scheduled),
			MTP_int(sending.options.scheduleRepeatPeriod),
			(sending.options.sendAs
				? sending.options.sendAs->input()
				: MTP_inputPeerEmpty()),
			MTPInputQuickReplyShortcut(),
			MTP_long(0), // effect
			MTP_long(starsPaid),
			Api::SuggestToMTP(sending.options.suggest),
			richMessage
		)).done([=](const MTPUpdates &result) {
			strong->api().applyUpdates(result);
			*sent = true;
			latch->countDown();
		}).fail([=](const MTP::Error &error) {
			LOG(("AyuForward: rich message send failed: %1"
				).arg(error.type()));
			latch->countDown();
		}).send();
	});

	const auto finished = (WaitForDownload(
		session,
		*latch,
		std::chrono::minutes(2),
		cancelled) == DownloadWaitResult::Completed);

	return finished && *sent;
}

} // namespace AyuSync
