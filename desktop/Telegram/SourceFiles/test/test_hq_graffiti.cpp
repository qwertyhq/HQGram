#include "ayu/hq_graffiti_image.h"

#include <QtCore/QCoreApplication>
#include <QtGui/QImageReader>
#include <cstdlib>
#include <iostream>

#define CHECK(...) do { \
	if (!(__VA_ARGS__)) { \
		std::cerr << #__VA_ARGS__ << '\n'; \
		std::abort(); \
	} \
} while (false)

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	auto canvas = Ayu::GraffitiCanvas();
	CHECK(canvas.size() == QSize(512, 512));
	CHECK(canvas.hasAlphaChannel());
	CHECK(canvas.pixelColor(0, 0).alpha() == 0);
	canvas.setPixelColor(256, 256, QColor(255, 0, 0, 255));
	const auto sticker = Ayu::EncodeGraffiti(canvas, true);
	CHECK(sticker.startsWith("RIFF"));
	CHECK(sticker.mid(8, 4) == "WEBP");
	const auto decoded = QImage::fromData(sticker, "WEBP");
	CHECK(decoded.size() == QSize(512, 512));
	CHECK(decoded.pixelColor(0, 0).alpha() == 0);
	CHECK(decoded.pixelColor(256, 256).alpha() == 255);
	const auto picture = Ayu::EncodeGraffiti(canvas, false);
	CHECK(picture.startsWith(QByteArray::fromHex("89504e470d0a1a0a")));
	CHECK(QImage::fromData(picture, "PNG").pixelColor(256, 256).red() == 255);
	CHECK(Ayu::EncodeGraffiti(QImage(), true).isEmpty());
	auto wide = QImage(1024, 256, QImage::Format_ARGB32_Premultiplied);
	wide.fill(Qt::green);
	const auto scaled = QImage::fromData(Ayu::EncodeGraffiti(wide, true));
	CHECK(scaled.size() == QSize(512, 512));
	CHECK(scaled.pixelColor(0, 0).alpha() == 0);
	CHECK(scaled.pixelColor(256, 256).green() == 255);
	std::cout << "HQ graffiti image tests passed\n";
}
