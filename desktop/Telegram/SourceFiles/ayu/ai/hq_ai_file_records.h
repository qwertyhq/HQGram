#pragma once

#include "ayu/ai/hq_ai_file_types.h"

#include <QtCore/QJsonObject>

namespace HqAi {

[[nodiscard]] inline QString AttachmentName(QString name) {
	name.replace('\\', '/');
	name = name.section('/', -1);
	for (auto i = name.size(); i > 0; --i) {
		const auto category = name[i - 1].category();
		if (category == QChar::Other_Format || category == QChar::Other_Control) {
			name.remove(i - 1, 1);
		}
	}
	return name.trimmed();
}

[[nodiscard]] inline QString DetachedAttachmentText(const QString &name) {
	return QString::fromLatin1("[file \"") + AttachmentName(name)
		+ QString::fromLatin1("\" is no longer attached]");
}

[[nodiscard]] inline QJsonObject AttachmentInput(const FileAttachment &file) {
	if (file.data.isEmpty()) {
		return { { "type", QString::fromLatin1("input_text") },
			{ "text", DetachedAttachmentText(file.name) } };
	}
	const auto data = QString::fromLatin1("data:") + file.mime
		+ QString::fromLatin1(";base64,") + QString::fromLatin1(file.data.toBase64());
	return file.photo ? QJsonObject{ { "type", QString::fromLatin1("input_image") },
		{ "image_url", data } } : QJsonObject{ { "type", QString::fromLatin1("input_file") },
		{ "filename", file.name }, { "file_data", data } };
}

[[nodiscard]] inline QJsonObject AttachmentRecord(const FileAttachment &file) {
	return { { "id", file.id }, { "name", file.name }, { "size", file.size },
		{ "kind", file.photo ? QString::fromLatin1("photo") : QString::fromLatin1("file") } };
}

[[nodiscard]] inline FileAttachment RestoreAttachment(const QJsonObject &record) {
	auto file = FileAttachment();
	file.id = record["id"].toString();
	file.name = AttachmentName(record["name"].toString());
	file.size = record["size"].toInteger();
	file.photo = record["kind"] == QString::fromLatin1("photo");
	return file;
}

} // namespace HqAi
