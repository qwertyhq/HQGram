#pragma once

#include "ayu/hq_lang.h"

namespace Ayu {

enum class UiPhrase {
	NoFonts,
	PreviewMessage,
	PreviewQuestion,
	Releases,
	AvatarMessage,
	Unknown,
	UnknownUser,
	UnknownPeer,
	UnknownAvatar,
	Beta,
	MiB,
	GiB,
	JpegFilter,
	PhotoFilename,
	Miami,
	Amsterdam,
	Singapore,
	UnknownDC,
	Bitrate,
	RegexError,
	RegexContext,
};

[[nodiscard]] inline QString UiText(UiPhrase phrase) {
	const auto ru = UseRussian();
	switch (phrase) {
	case UiPhrase::NoFonts:
		return ru ? u"Шрифты не найдены."_q : u"No fonts found."_q;
	case UiPhrase::PreviewMessage:
		return ru ? u"Пора выйти на улицу и прогуляться…"_q
			: u"You need to go outside and touch some grass..."_q;
	case UiPhrase::PreviewQuestion:
		return ru ? u"Когда обновление?"_q : u"Update wehn?"_q;
	case UiPhrase::Releases:
		return ru ? u"Обновления HQGram"_q : u"HQGram Releases"_q;
	case UiPhrase::AvatarMessage:
		return ru ? u"Лучше поздно, чем никогда"_q : u"Better late than never"_q;
	case UiPhrase::Unknown:
		return ru ? u"Неизвестно"_q : u"Unknown"_q;
	case UiPhrase::UnknownUser:
		return ru ? u"Неизвестный пользователь, ID %1"_q : u"unknown user: %1"_q;
	case UiPhrase::UnknownPeer:
		return ru ? u"Неизвестный чат (ID %1)"_q : u"UNKNOWN (ID: %1)"_q;
	case UiPhrase::UnknownAvatar:
		return ru ? u"Н"_q : u"U"_q;
	case UiPhrase::Beta:
		return ru ? u"БЕТА"_q : u"BETA"_q;
	case UiPhrase::MiB:
		return ru ? u"%1 МиБ"_q : u"%1 MiB"_q;
	case UiPhrase::GiB:
		return ru ? u"%1 ГиБ"_q : u"%1 GiB"_q;
	case UiPhrase::JpegFilter:
		return ru ? u"Изображение JPEG (*.jpg);;"_q : u"JPEG Image (*.jpg);;"_q;
	case UiPhrase::PhotoFilename:
		return ru ? u"фото"_q : u"photo"_q;
	case UiPhrase::Miami:
		return ru ? u"Майами, Флорида, США"_q : u"Miami FL, USA"_q;
	case UiPhrase::Amsterdam:
		return ru ? u"Амстердам, Нидерланды"_q : u"Amsterdam, NL"_q;
	case UiPhrase::Singapore:
		return ru ? u"Сингапур"_q : u"Singapore, SG"_q;
	case UiPhrase::UnknownDC:
		return ru ? u"Неизвестный дата-центр"_q : u"DC_UNKNOWN"_q;
	case UiPhrase::Bitrate:
		return ru ? u"%1 кбит/с"_q : u"%1 kbps"_q;
	case UiPhrase::RegexError:
		return ru ? u"Ошибка выражения в позиции %1"_q : u"Invalid expression at %1"_q;
	case UiPhrase::RegexContext:
		return ru ? u" (рядом с «%1» → «%2»)"_q : u" (near: '%1' -> '%2')"_q;
	}
	return {};
}

} // namespace Ayu
