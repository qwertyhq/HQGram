#include "ayu/hq_graffiti.h"

#include "ayu/hq_graffiti_image.h"
#include "ayu/hq_graffiti_lang.h"
#include "editor/editor_layer_widget.h"
#include "editor/photo_editor.h"
#include "lang/lang_keys.h"
#include "ui/layers/generic_box.h"
#include "window/window_session_controller.h"

namespace Ayu {

void ShowGraffiti(
		not_null<QWidget*> parent,
		not_null<Window::SessionController*> controller,
		Fn<void(QImage &&image, QByteArray &&content, bool sticker)> done) {
	auto canvas = GraffitiCanvas();
	auto photo = std::make_shared<Image>(QImage(canvas));
	auto editor = base::make_unique_q<Editor::PhotoEditor>(
		parent,
		controller->uiShow(),
		controller->uiShow(),
		std::move(photo),
		Editor::PhotoModifications(),
		Editor::EditorData{
			.confirm = GraffitiText(GraffitiPhrase::Continue),
			.exactSize = canvas.size(),
			.keepAspectRatio = true,
			.fixedCrop = true,
			.graffiti = true,
		});
	const auto raw = editor.get();
	auto layer = std::make_unique<Editor::LayerWidget>(
		parent,
		std::move(editor));
	Editor::InitEditorLayer(layer.get(), raw, crl::guard(controller, [=](
			const Editor::PhotoModifications &mods) {
		const auto image = Editor::ImageModified(canvas, mods);
		controller->show(Box([=](not_null<Ui::GenericBox*> box) {
			box->setTitle(rpl::single(GraffitiText(GraffitiPhrase::Title)));
			const auto send = [=](bool sticker) {
				auto content = EncodeGraffiti(image, sticker);
				if (content.isEmpty()) {
					controller->showToast(GraffitiText(GraffitiPhrase::Failed));
					return;
				}
				box->closeBox();
				done(QImage(image), std::move(content), sticker);
			};
			box->addButton(
				rpl::single(GraffitiText(GraffitiPhrase::Sticker)),
				[=] { send(true); });
			box->addButton(
				rpl::single(GraffitiText(GraffitiPhrase::Picture)),
				[=] { send(false); });
			box->addButton(tr::lng_cancel(), [=] { box->closeBox(); });
		}), Ui::LayerOption::KeepOther);
	}));
	controller->showLayer(std::move(layer), Ui::LayerOption::KeepOther);
}

} // namespace Ayu
