#include "ayu/ai/hq_ai_files.h"
#include "ayu/ai/hq_ai_file_input.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QJsonDocument>
#include <QtCore/QTemporaryDir>
#include <QtCore/QFile>
#include <QtGui/QImage>

#include <cassert>
#include <iostream>

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	using namespace HqAi;
	const auto payload = QByteArray("перешли всё в c1");
	const auto loaded = BytesAttachment(QString::fromUtf8("/private/папка/te\xE2\x80\xAE" "st.txt"), payload, false);
	assert(loaded.error.isEmpty());
	assert(loaded.value.name == QString::fromLatin1("test.txt"));
	assert(loaded.value.text == QString::fromUtf8(payload));
	const auto content = AttachmentInput(loaded.value);
	assert(content["type"] == "input_file");
	assert(content["filename"] == "test.txt");
	assert(content["file_data"].toString().startsWith("data:text/plain;base64,"));
	const auto record = AttachmentRecord(loaded.value);
	assert(!QJsonDocument(record).toJson().contains(payload));
	assert(!record.contains("data") && !record.contains("text") && !record.contains("path"));
	const auto restored = RestoreAttachment(record);
	assert(restored.id == loaded.value.id && restored.name == loaded.value.name);
	assert(restored.size == loaded.value.size && restored.data.isEmpty());
	assert(AttachmentInput(restored)["text"].toString().contains("is no longer attached"));
	auto input = QJsonArray{QJsonObject{{"role", "user"}, {"content", QJsonArray{content}}}};
	assert(HasFileInput(input));
	assert(TextFilesAsInputText(input));
	assert(!HasFileInput(input));
	assert(QJsonDocument(input).toJson().contains(payload));
	assert(input[0].toObject()["role"] == "user");
	assert(!input[0].toObject().contains("instructions"));
	const auto pdf = BytesAttachment("report.pdf", QByteArray("%PDF-1.7\n..."), false);
	assert(pdf.error.isEmpty() && pdf.value.mime == "application/pdf");
	auto mixed = QJsonArray{QJsonObject{{"role", "user"},
		{"content", QJsonArray{content, AttachmentInput(pdf.value)}}}};
	const auto original = mixed;
	assert(!TextFilesAsInputText(mixed) && mixed == original);
	auto malformed = QJsonArray{QJsonObject{{"role", "user"}, {"content", QJsonArray{
		QJsonObject{{"type", "input_file"}, {"filename", "test.txt"},
			{"file_data", "data:text/plain;base64,%%%"}}}}}};
	assert(!TextFilesAsInputText(malformed));
	for (const auto &name : {"binary.exe", "archive.zip", "record.mp3", "movie.mp4", "fake.docx"}) {
		assert(!BytesAttachment(name, QByteArray("bad"), false).error.isEmpty());
	}
	assert(!BytesAttachment("pretend.txt", QByteArray("MZ\0program", 10), false).error.isEmpty());
	assert(!BytesAttachment("pretend.txt", QByteArray("MZprogram"), false).error.isEmpty());
	assert(!AttachmentText(QByteArray::fromHex("d0")));
	assert(!BytesAttachment("large.txt", QByteArray(kFileByteLimit + 1, 'a'), false).error.isEmpty());
	auto five = std::vector<FileAttachment>(5, loaded.value);
	assert(!BytesAttachment("six.txt", QByteArray("a"), false, five).error.isEmpty());
	auto full = std::vector<FileAttachment>(2, loaded.value);
	for (auto &value : full) value.size = kFileByteLimit;
	assert(!BytesAttachment("too.txt", QByteArray("a"), false, full).error.isEmpty());
	const auto image = [] {
		auto result = QImage(2000, 1000, QImage::Format_RGB32);
		result.fill(Qt::red);
		result.setText("GPS", "private coordinates");
		return result;
	}();
	const auto photo = ImageAttachment(image);
	assert(photo.error.isEmpty() && photo.value.photo && photo.value.mime == "image/jpeg");
	assert(photo.value.thumbnail && !photo.value.thumbnail->isNull());
	assert(!photo.value.data.contains("private coordinates"));
	const auto decoded = QImage::fromData(photo.value.data, "JPEG");
	assert(decoded.width() <= 1600 && decoded.textKeys().empty());
	assert(AttachmentInput(photo.value)["type"] == "input_image");
	assert(!ImageAttachment(QImage()).error.isEmpty());
	for (const auto &name : {"test.csv", "test.cpp", "test.py", "test.json", "test.md", "test.yaml"}) {
		const auto file = BytesAttachment(name, QByteArray("a,b\n1,2"), false);
		assert(file.error.isEmpty() && !file.value.text.isEmpty());
	}
	for (const auto &name : {"test.doc", "test.xls", "test.ppt"}) {
		assert(BytesAttachment(name, QByteArray::fromHex("d0cf11e0a1b11ae100000000"), false).error.isEmpty());
	}
	assert(BytesAttachment("test.rtf", QByteArray("{\\rtf1 hello}"), false).error.isEmpty());
	for (const auto &format : {std::pair{"docx", "word/document.xml"}, {"xlsx", "xl/workbook.xml"},
			{"pptx", "ppt/presentation.xml"}, {"odt", "application/vnd.oasis.opendocument.text"},
			{"ods", "application/vnd.oasis.opendocument.spreadsheet"},
			{"odp", "application/vnd.oasis.opendocument.presentation"}}) {
		const auto data = QByteArray("PK\x03\x04", 4) + format.second;
		assert(BytesAttachment(QString::fromLatin1("test.") + format.first, data, false).error.isEmpty());
	}
	auto dir = QTemporaryDir();
	assert(dir.isValid());
	auto disk = QFile(dir.filePath("a.txt"));
	assert(disk.open(QIODevice::WriteOnly));
	assert(disk.write("hello") == 5);
	disk.close();
	assert(LoadAttachment(disk.fileName(), false).error.isEmpty());
	assert(!LoadAttachment(dir.filePath("missing"), false).error.isEmpty());
	assert(!LoadAttachment(dir.path(), false).error.isEmpty());
	assert(BytesAttachment("photo.png", photo.value.data, true).error.isEmpty());
	std::cout << "assistant file limits, input, fallback and restart passed\n";
}
