#pragma once

#include <QtCore/QBuffer>
#include <QtCore/QByteArray>
#include <QtGui/QImage>
#include <QtGui/QPainter>

#include <gsl/gsl>

#include <algorithm>
#include <functional>

class HistoryItem;
namespace Ui { class GenericBox; }

namespace HqAi {

[[nodiscard]] inline QByteArray EncodePhoto(const QImage &source) {
	constexpr auto kSideLimit = 1600;
	constexpr auto kByteLimit = 2 * 1024 * 1024;
	if (source.isNull()) {
		return {};
	}
	auto size = (std::max(source.width(), source.height()) > kSideLimit)
		? source.size().scaled(kSideLimit, kSideLimit, Qt::KeepAspectRatio)
		: source.size();
	size.setWidth(std::max(size.width(), 1));
	size.setHeight(std::max(size.height(), 1));
	// A fresh pixel buffer leaves location, camera and text metadata behind.
	auto image = QImage(size, QImage::Format_RGB32);
	image.fill(Qt::white);
	{
		auto painter = QPainter(&image);
		painter.setRenderHint(QPainter::SmoothPixmapTransform);
		painter.drawImage(image.rect(), source);
	}
	for (const auto quality : { 85, 70, 55, 40 }) {
		auto bytes = QByteArray();
		auto buffer = QBuffer(&bytes);
		if (!buffer.open(QIODevice::WriteOnly)
			|| !image.save(&buffer, "JPEG", quality)) {
			return {};
		}
		if (bytes.size() <= kByteLimit) {
			return bytes;
		}
	}
	return {};
}

[[nodiscard]] bool IsPhoto(HistoryItem *item);
[[nodiscard]] std::function<void()> LoadPhoto(
	gsl::not_null<Ui::GenericBox*> box,
	gsl::not_null<HistoryItem*> item,
	std::function<void(QByteArray)> done);

} // namespace HqAi
