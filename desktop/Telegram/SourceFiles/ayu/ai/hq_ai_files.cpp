#include "ayu/ai/hq_ai_files.h"

#include "ayu/ai/hq_ai_file_input.h"
#include "ayu/ai/hq_ai_photo.h"

#include <QtCore/QBuffer>
#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QHash>
#include <QtCore/QUuid>
#include <QtGui/QImageReader>

namespace HqAi {
namespace {

QString LimitError(qint64 size, const std::vector<FileAttachment> &existing) {
	if (size > kFileByteLimit) {
		return QString::fromLatin1("file_too_large");
	} else if (existing.size() >= kAttachmentLimit) {
		return QString::fromLatin1("too_many_files");
	}
	auto total = size;
	for (const auto &file : existing) {
		total += file.size;
	}
	return total > kAttachmentByteLimit
		? QString::fromLatin1("total_too_large") : QString();
}

QString MimeForFile(const QString &name, const QByteArray &bytes) {
	const auto extension = QFileInfo(name).suffix().toLower();
	const auto text = QStringList{ "txt", "text", "log", "md", "markdown", "csv", "tsv",
		"json", "jsonl", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf", "c", "h",
		"cc", "cpp", "cxx", "hpp", "m", "mm", "cs", "java", "kt", "kts", "swift", "py",
		"pyi", "js", "jsx", "ts", "tsx", "html", "htm", "css", "scss", "less", "sql",
		"go", "rs", "rb", "php", "lua", "r", "dart", "vue", "svelte", "sh", "bash",
		"zsh", "fish", "ps1", "bat", "cmd", "tex", "ipynb", "diff", "patch", "svg" };
	if (text.contains(extension)) {
		if (bytes.startsWith("MZ") || bytes.startsWith(QByteArray::fromHex("7f454c46"))
			|| !AttachmentText(bytes)) {
			return {};
		}
		if (extension == QString::fromLatin1("csv")) {
			return QString::fromLatin1("text/csv");
		} else if (extension == QString::fromLatin1("tsv")) {
			return QString::fromLatin1("text/tab-separated-values");
		} else if (extension == QString::fromLatin1("json") || extension == QString::fromLatin1("ipynb")) {
			return QString::fromLatin1("application/json");
		} else if (extension == QString::fromLatin1("xml")) {
			return QString::fromLatin1("application/xml");
		}
		return QString::fromLatin1("text/plain");
	}
	if (extension == QString::fromLatin1("pdf")) {
		return bytes.startsWith("%PDF-") ? QString::fromLatin1("application/pdf") : QString();
	} else if (extension == QString::fromLatin1("rtf")) {
		return bytes.startsWith("{\\rtf") ? QString::fromLatin1("application/rtf") : QString();
	}
	const auto ole = QHash<QString, QString>{
		{ "doc", "application/msword" },
		{ "xls", "application/vnd.ms-excel" },
		{ "ppt", "application/vnd.ms-powerpoint" },
	};
	if (ole.contains(extension)) {
		return bytes.startsWith(QByteArray::fromHex("d0cf11e0a1b11ae1"))
			? ole[extension] : QString();
	}
	const auto office = QHash<QString, std::pair<QByteArray, QString>>{
		{ "docx", { "word/document.xml", "application/vnd.openxmlformats-officedocument.wordprocessingml.document" } },
		{ "xlsx", { "xl/workbook.xml", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" } },
		{ "pptx", { "ppt/presentation.xml", "application/vnd.openxmlformats-officedocument.presentationml.presentation" } },
		{ "odt", { "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.text" } },
		{ "ods", { "application/vnd.oasis.opendocument.spreadsheet", "application/vnd.oasis.opendocument.spreadsheet" } },
		{ "odp", { "application/vnd.oasis.opendocument.presentation", "application/vnd.oasis.opendocument.presentation" } },
	};
	const auto found = office.constFind(extension);
	return found != office.cend() && bytes.startsWith(QByteArray("PK\x03\x04", 4))
		&& bytes.contains(found->first) ? found->second : QString();
}

AttachmentResult PhotoAttachment(
		QString name,
		const QImage &image,
		const std::vector<FileAttachment> &existing) {
	auto bytes = EncodePhoto(image);
	if (bytes.isEmpty()) {
		return { {}, QString::fromLatin1("invalid_photo") };
	}
	if (const auto error = LimitError(bytes.size(), existing); !error.isEmpty()) {
		return { {}, error };
	}
	auto file = FileAttachment();
	file.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
	file.name = AttachmentName(std::move(name));
	if (file.name.isEmpty()) {
		file.name = QString::fromLatin1("photo.jpg");
	} else {
		file.name = QFileInfo(file.name).completeBaseName() + QString::fromLatin1(".jpg");
	}
	file.mime = QString::fromLatin1("image/jpeg");
	file.photo = true;
	file.size = bytes.size();
	file.data = std::move(bytes);
	file.thumbnail = std::make_shared<QImage>(QImage::fromData(file.data, "JPEG"));
	return { std::move(file), {} };
}

} // namespace

AttachmentResult BytesAttachment(
		QString name,
		QByteArray data,
		bool photo,
		const std::vector<FileAttachment> &existing) {
	if (const auto error = LimitError(data.size(), existing); !error.isEmpty()) {
		return { {}, error };
	}
	name = AttachmentName(std::move(name));
	if (photo) {
		auto buffer = QBuffer(&data);
		buffer.open(QIODevice::ReadOnly);
		auto reader = QImageReader(&buffer);
		reader.setAutoTransform(true);
		const auto size = reader.size();
		if (!size.isValid() || qint64(size.width()) * size.height() > 100 * 1000 * 1000) {
			return { {}, QString::fromLatin1("invalid_photo") };
		}
		if (std::max(size.width(), size.height()) > 1600) {
			reader.setScaledSize(size.scaled(1600, 1600, Qt::KeepAspectRatio));
		}
		return PhotoAttachment(std::move(name), reader.read(), existing);
	}
	const auto mime = MimeForFile(name, data);
	if (mime.isEmpty() || data.isEmpty()) {
		return { {}, QString::fromLatin1("unsupported_file") };
	}
	auto file = FileAttachment();
	file.id = QUuid::createUuid().toString(QUuid::WithoutBraces);
	file.name = std::move(name);
	file.mime = mime;
	file.size = data.size();
	file.data = std::move(data);
	if (TextFileMime(file.mime)) {
		file.text = AttachmentText(file.data).value_or(QString());
	}
	return { std::move(file), {} };
}

AttachmentResult LoadAttachment(
		const QString &path,
		bool photo,
		const std::vector<FileAttachment> &existing) {
	if (!QFileInfo(path).isFile()) {
		return { {}, QString::fromLatin1("file_unavailable") };
	}
	auto file = QFile(path);
	if (!file.open(QIODevice::ReadOnly)) {
		return { {}, QString::fromLatin1("file_unavailable") };
	}
	if (const auto error = LimitError(file.size(), existing); !error.isEmpty()) {
		return { {}, error };
	}
	const auto bytes = file.read(kFileByteLimit + 1);
	if (file.error() != QFileDevice::NoError) {
		return { {}, QString::fromLatin1("file_unavailable") };
	}
	return BytesAttachment(QFileInfo(path).fileName(), bytes, photo, existing);
}

AttachmentResult ImageAttachment(
		const QImage &image,
		const std::vector<FileAttachment> &existing) {
	return PhotoAttachment(QString::fromLatin1("photo.jpg"), image, existing);
}


} // namespace HqAi
