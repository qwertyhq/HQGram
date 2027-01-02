// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#pragma once

#include "apiwrap.h"
#include "base/flat_map.h"
#include "base/random.h"
#include "base/weak_ptr.h"
#include "data/data_document.h"
#include "data/data_media_types.h"
#include "data/data_photo.h"
#include "history/history_item.h"
#include "storage/file_download.h"
#include "storage/file_upload.h"
#include "storage/storage_account.h"
#include "ui/chat/attach/attach_prepare.h"

namespace Iv {
struct RichPage;
} // namespace Iv

namespace AyuSync {

using LoadedPaths = base::flat_map<FullMsgId, QString>;

struct UploadedFile
{
	PhotoData *photo = nullptr;
	DocumentData *document = nullptr;
};

struct MediaToLoad
{
	FullMsgId origin;
	DocumentData *document = nullptr;
	PhotoData *photo = nullptr;
};

// The functions with a weak session run on a worker thread. The session may
// end meanwhile, so it and its data are touched only on the main thread.
// This one calls back there, and returns false if the session has ended.
bool withSession(
	const base::weak_ptr<Main::Session> &session,
	Fn<void(not_null<Main::Session*>)> callback);

QString pathForSave(not_null<Main::Session*> session);
QString documentFileName(not_null<DocumentData*> document);
QString filePath(
	not_null<Main::Session*> session,
	not_null<PhotoData*> photo);
qint64 fileSize(const QString &path);
[[nodiscard]] LoadedPaths loadMedia(
	const base::weak_ptr<Main::Session> &session,
	const std::vector<MediaToLoad> &media,
	const Fn<bool()> &cancelled);
void sendMessageSync(
	const base::weak_ptr<Main::Session> &session,
	Api::MessageToSend &&message,
	const Fn<bool()> &cancelled);

void sendDocumentSync(
	const base::weak_ptr<Main::Session> &session,
	Ui::PreparedGroup &group,
	SendMediaType type,
	const Api::SendAction &action,
	const Fn<bool()> &cancelled);

void sendStickerSync(
	const base::weak_ptr<Main::Session> &session,
	Api::MessageToSend &&message,
	not_null<DocumentData*> document,
	const Fn<bool()> &cancelled);
[[nodiscard]] QString loadPhotoSync(
	const base::weak_ptr<Main::Session> &session,
	not_null<PhotoData*> photo,
	Data::FileOrigin origin,
	const Fn<bool()> &cancelled);
[[nodiscard]] QString loadDocumentSync(
	const base::weak_ptr<Main::Session> &session,
	not_null<DocumentData*> document,
	Data::FileOrigin origin,
	const Fn<bool()> &cancelled);
void forwardMessagesSync(
	const base::weak_ptr<Main::Session> &session,
	const std::vector<FullMsgId> &ids,
	const ApiWrap::SendAction &action,
	Data::ForwardOptions options,
	const Fn<bool()> &cancelled);
void sendVoiceSync(
	const base::weak_ptr<Main::Session> &session,
	const QByteArray &data,
	int64_t duration,
	bool video,
	Api::MessageToSend &&message,
	const Fn<bool()> &cancelled);

UploadedFile uploadFileSync(
	const base::weak_ptr<Main::Session> &session,
	not_null<History*> history,
	const QString &path,
	SendMediaType type,
	bool forceFile,
	const QString &displayName,
	const Fn<bool()> &cancelled);

std::shared_ptr<const Iv::RichPage> loadFullRichPageSync(
	const base::weak_ptr<Main::Session> &session,
	FullMsgId itemId,
	const Fn<bool()> &cancelled);

bool sendRichMessageSync(
	const base::weak_ptr<Main::Session> &session,
	const MTPInputRichMessage &richMessage,
	const Api::SendAction &action,
	const Fn<bool()> &cancelled);

} // namespace AyuSync
