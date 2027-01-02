#pragma once

#include "ayu/data/entities.h"

namespace Window {
class SessionController;
} // namespace Window

class PeerData;

namespace Ayu::Archive {

[[nodiscard]] QString AttachmentLabel(int type, const QString &path);
void SaveAttachment(
	not_null<QWidget*> parent,
	not_null<Window::SessionController*> controller,
	ID dialogId,
	const QString &path);
void ShowSearch(
	not_null<Window::SessionController*> controller,
	PeerData *peer = nullptr);

} // namespace Ayu::Archive
