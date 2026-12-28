#pragma once

namespace ChatHelpers {
class Show;
} // namespace ChatHelpers

namespace Ui {
struct PreparedFile;
} // namespace Ui

namespace Window {
class SessionController;
} // namespace Window

class DocumentData;
class HistoryItem;

namespace Ayu::Voice {

[[nodiscard]] bool CanConvert(const Ui::PreparedFile &file);
void Prepare(
	std::shared_ptr<ChatHelpers::Show> show,
	QString path,
	QByteArray content,
	Fn<void(Ui::PreparedFile)> done,
	std::shared_ptr<const QString> source = nullptr);
void SendReceived(
	not_null<Window::SessionController*> controller,
	not_null<DocumentData*> document,
	not_null<HistoryItem*> item);

} // namespace Ayu::Voice
