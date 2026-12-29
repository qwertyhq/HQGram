#pragma once

#include <QtCore/QByteArray>
#include <QtCore/QJsonArray>
#include <QtCore/QJsonObject>
#include <QtCore/QStringConverter>
#include <QtCore/QStringList>

#include <optional>

namespace HqAi {

[[nodiscard]] inline bool TextFileMime(const QString &mime) {
	return mime.startsWith(QString::fromLatin1("text/"))
		|| QStringList{ QString::fromLatin1("application/json"),
			QString::fromLatin1("application/xml"),
			QString::fromLatin1("application/javascript"),
			QString::fromLatin1("application/x-yaml") }.contains(mime);
}

[[nodiscard]] inline std::optional<QString> AttachmentText(const QByteArray &data) {
	const auto encoding = QStringConverter::encodingForData(data)
		.value_or(QStringConverter::Utf8);
	auto decoder = QStringDecoder(encoding, QStringConverter::Flag::Stateless);
	auto text = QString(decoder(data));
	if (decoder.hasError()) {
		return std::nullopt;
	}
	for (const auto ch : text) {
		if (ch.category() == QChar::Other_Control && ch != '\n' && ch != '\r' && ch != '\t') {
			return std::nullopt;
		}
	}
	return text;
}

[[nodiscard]] inline bool HasFileInput(const QJsonArray &input) {
	for (const auto &message : input) {
		for (const auto &part : message.toObject()["content"].toArray()) {
			if (part.toObject()["type"] == QString::fromLatin1("input_file")) {
				return true;
			}
		}
	}
	return false;
}

[[nodiscard]] inline bool TextFilesAsInputText(QJsonArray &input) {
	auto converted = input;
	auto changed = false;
	for (auto i = 0; i != converted.size(); ++i) {
		auto message = converted[i].toObject();
		auto content = message["content"].toArray();
		for (auto j = 0; j != content.size(); ++j) {
			const auto part = content[j].toObject();
			if (part["type"] != QString::fromLatin1("input_file")) {
				continue;
			}
			const auto uri = part["file_data"].toString();
			const auto split = uri.indexOf(QString::fromLatin1(";base64,"));
			if (!uri.startsWith(QString::fromLatin1("data:")) || split < 0
				|| !TextFileMime(uri.mid(5, split - 5))) {
				return false;
			}
			const auto decoded = QByteArray::fromBase64Encoding(uri.mid(split + 8).toLatin1(),
				QByteArray::AbortOnBase64DecodingErrors);
			const auto text = decoded ? AttachmentText(decoded.decoded) : std::nullopt;
			if (!text) {
				return false;
			}
			content[j] = QJsonObject{
				{ "type", QString::fromLatin1("input_text") },
				{ "text", QString::fromLatin1("[file \"") + part["filename"].toString()
					+ QString::fromLatin1("\"]\n") + *text },
			};
			changed = true;
		}
		if (message["content"].isArray()) {
			message["content"] = content;
			converted[i] = message;
		}
	}
	if (changed) {
		input = std::move(converted);
	}
	return changed;
}

} // namespace HqAi
