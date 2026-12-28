#pragma once

#include <QtCore/QBuffer>
#include <QtGui/QImage>
#include <QtGui/QPainter>

namespace Ayu {

inline constexpr auto kGraffitiSide = 512;

[[nodiscard]] inline QImage GraffitiCanvas() {
	auto result = QImage(
		kGraffitiSide,
		kGraffitiSide,
		QImage::Format_ARGB32_Premultiplied);
	result.fill(Qt::transparent);
	return result;
}

[[nodiscard]] inline QByteArray EncodeGraffiti(
		const QImage &image,
		bool sticker) {
	if (image.isNull()) {
		return {};
	}
	auto canvas = GraffitiCanvas();
	{
		auto p = QPainter(&canvas);
		const auto scaled = image.scaled(
			canvas.size(),
			Qt::KeepAspectRatio,
			Qt::SmoothTransformation);
		p.drawImage(QPoint(
			(canvas.width() - scaled.width()) / 2,
			(canvas.height() - scaled.height()) / 2), scaled);
	}
	auto bytes = QByteArray();
	auto buffer = QBuffer(&bytes);
	if (!buffer.open(QIODevice::WriteOnly)
		|| !canvas.save(&buffer, sticker ? "WEBP" : "PNG", 100)) {
		return {};
	}
	return bytes;
}

} // namespace Ayu
