#pragma once

#include "ayu/ai/hq_ai_file_records.h"

#include <QtCore/QJsonObject>

namespace HqAi {

[[nodiscard]] AttachmentResult BytesAttachment(
	QString name,
	QByteArray data,
	bool photo,
	const std::vector<FileAttachment> &existing = {});
[[nodiscard]] AttachmentResult LoadAttachment(
	const QString &path,
	bool photo,
	const std::vector<FileAttachment> &existing = {});
[[nodiscard]] AttachmentResult ImageAttachment(
	const QImage &image,
	const std::vector<FileAttachment> &existing = {});

} // namespace HqAi
