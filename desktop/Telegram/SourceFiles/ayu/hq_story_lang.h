#pragma once

#include "ayu/hq_lang.h"

namespace Ayu::StoryLang {

[[nodiscard]] inline QString Text(const char16_t *ru, const char16_t *en) {
	return QString::fromUtf16(UseRussian() ? ru : en);
}

[[nodiscard]] inline QString OpenHidden() {
	return Text(u"Открыть скрытно", u"Open hidden");
}

[[nodiscard]] inline QString Toggle(bool hidden) {
	return hidden
		? Text(u"Призрак включён для просмотра", u"Ghost is on for this viewer")
		: Text(u"Призрак выключен для просмотра", u"Ghost is off for this viewer");
}

[[nodiscard]] inline QString Notice(bool hidden) {
	return hidden
		? Text(
			u"Просмотр скрыт. Реакции и ответы видны автору. Уже отправленные просмотры отозвать нельзя.",
			u"Views are hidden. The author can see reactions and replies. Views already sent cannot be withdrawn.")
		: Text(
			u"Новые просмотры видны автору. Ранее скрытые истории останутся скрытыми.",
			u"The author can see new views. Previously hidden stories stay hidden.");
}

} // namespace Ayu::StoryLang
