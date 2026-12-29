#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QString>

#include <memory>
#include <vector>

class QImage;

namespace HqAi {

inline constexpr auto kAttachmentLimit = 5;
inline constexpr auto kFileByteLimit = 10 * 1024 * 1024;
inline constexpr auto kAttachmentByteLimit = 20 * 1024 * 1024;

struct FileAttachment {
	QString id;
	QString name;
	QString mime;
	qint64 size = 0;
	bool photo = false;
	QByteArray data;
	QString text;
	std::shared_ptr<QImage> thumbnail;
};

struct AttachmentResult {
	FileAttachment value;
	QString error;
};

} // namespace HqAi
