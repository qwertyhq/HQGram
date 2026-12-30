#pragma once

#include "rpl/producer.h"

#include <iterator>
#include <string_view>

class QString;
class QWidget;
namespace Ui { class RpWidget; class VerticalLayout; }
namespace Window { class SessionController; }

namespace HqAi {

class Dialog;

struct Mascot {
	const char *id;
	const char *en;
	const char *ru;
};

inline constexpr Mascot kMascots[] = {
	{ "planet", "Orbi", "Орби" },
	{ "robot", "Byte", "Байт" },
	{ "cat", "Cosmo", "Космо" },
	{ "ghost", "Boo", "Бу" },
	{ "owl", "Owl", "Сова" },
	{ "capybara", "Kapi", "Капи" },
	{ "none", "No mascot", "Без маскота" },
};

[[nodiscard]] constexpr int MascotIndex(std::string_view id) {
	for (auto i = 0; i != std::size(kMascots); ++i) {
		if (id == kMascots[i].id) {
			return i;
		}
	}
	return 0;
}

enum class MascotPose { Hello, Think, Happy, Sorry };

struct MascotState {
	bool working = false;
	bool waiting = false;
	bool failed = false;
	bool finished = false;
	bool conversationChanged = false;
};

[[nodiscard]] constexpr MascotPose ChooseMascotPose(MascotState state) {
	using Pose = MascotPose;
	return state.working
		? (state.waiting ? Pose::Hello : Pose::Think)
		: state.failed ? Pose::Sorry
		: (state.finished && !state.conversationChanged) ? Pose::Happy
		: Pose::Hello;
}

void ShowMascots(Window::SessionController *controller);
[[nodiscard]] QString MascotName();
[[nodiscard]] bool MascotEnabled();
[[nodiscard]] rpl::producer<> MascotChanges();
[[nodiscard]] Ui::RpWidget *CreateMascotHeader(QWidget *parent, Dialog *dialog);
void AddWelcomeMascot(
	Ui::VerticalLayout *list,
	Ui::RpWidget *chat,
	Window::SessionController *controller);
void AddMascotError(Ui::VerticalLayout *row, const QString &text);

} // namespace HqAi
