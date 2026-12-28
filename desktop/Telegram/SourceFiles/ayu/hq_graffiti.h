#pragma once

namespace Window {
class SessionController;
} // namespace Window

namespace Ayu {

void ShowGraffiti(
	not_null<QWidget*> parent,
	not_null<Window::SessionController*> controller,
	Fn<void(QImage &&image, QByteArray &&content, bool sticker)> done);

} // namespace Ayu
