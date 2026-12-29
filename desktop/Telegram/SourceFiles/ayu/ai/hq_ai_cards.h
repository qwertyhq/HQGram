#pragma once

namespace Ui { class VerticalLayout; }
namespace Window { class SessionController; }

namespace HqAi {

struct ActionCard;
class Dialog;

void AddCard(
	not_null<Ui::VerticalLayout*> layout,
	not_null<Window::SessionController*> controller,
	Dialog *dialog,
	const ActionCard &card);

} // namespace HqAi
