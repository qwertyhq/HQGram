#include "ayu/ai/hq_ai_photo.h"

#include <QtCore/QCoreApplication>
#include <QtGui/QColorSpace>

#include <algorithm>
#include <cassert>
#include <iostream>
#include <random>

namespace {

void CheckJpeg(const QByteArray &bytes, QSize expected) {
	assert(!bytes.isEmpty());
	assert(bytes.size() <= 2 * 1024 * 1024);
	assert(bytes.startsWith(QByteArray::fromHex("ffd8")));
	assert(!bytes.contains("Exif"));
	assert(!bytes.contains("GPSLatitude"));
	assert(!bytes.contains("private location"));
	const auto result = QImage::fromData(bytes, "JPEG");
	assert(!result.isNull());
	assert(result.size() == expected);
	assert(std::max(result.width(), result.height()) <= 1600);
	assert(result.textKeys().empty());
}

} // namespace

int main(int argc, char *argv[]) {
	const auto application = QCoreApplication(argc, argv);
	using namespace HqAi;
	assert(EncodePhoto(QImage()).isEmpty());
	auto image = QImage(QSize(3200, 2400), QImage::Format_RGB32);
	image.fill(Qt::red);
	image.setText(QString::fromLatin1("GPSLatitude"),
		QString::fromLatin1("private location"));
	image.setColorSpace(QColorSpace::SRgb);
	CheckJpeg(EncodePhoto(image), QSize(1600, 1200));

	auto original = QByteArray();
	{
		auto buffer = QBuffer(&original);
		assert(buffer.open(QIODevice::WriteOnly));
		assert(image.save(&buffer, "JPEG"));
	}
	const auto exif = QByteArray::fromHex(
		"ffe1002245786966000049492a0008000000010012010300010000000100000000000000");
	original.insert(2, exif);
	assert(original.contains("Exif"));
	const auto decoded = QImage::fromData(original, "JPEG");
	assert(!decoded.isNull());
	CheckJpeg(EncodePhoto(decoded), QSize(1600, 1200));

	image = QImage(QSize(600, 2400), QImage::Format_RGB32);
	image.fill(Qt::green);
	CheckJpeg(EncodePhoto(image), QSize(400, 1600));
	image = QImage(QSize(1, 4000), QImage::Format_RGB32);
	image.fill(Qt::blue);
	CheckJpeg(EncodePhoto(image), QSize(1, 1600));
	image = QImage(QSize(80, 60), QImage::Format_ARGB32);
	image.fill(Qt::transparent);
	const auto transparent = EncodePhoto(image);
	CheckJpeg(transparent, image.size());
	assert(QImage::fromData(transparent).pixelColor(0, 0) == QColor(Qt::white));

	image = QImage(QSize(1600, 1600), QImage::Format_RGB32);
	auto generator = std::mt19937(1);
	for (auto row = 0; row != image.height(); ++row) {
		auto pixels = reinterpret_cast<QRgb*>(image.scanLine(row));
		for (auto column = 0; column != image.width(); ++column) {
			pixels[column] = QRgb(generator()) | 0xff000000U;
		}
	}
	CheckJpeg(EncodePhoto(image), image.size());
	std::cout << "AI photo preparation tests passed\n";
}
