#pragma once

#include "ayu/hq_lang.h"
#include "rpl/rpl.h"

namespace Ayu {

enum class ArchivePhrase {
	Search,
	SearchChat,
	Text,
	Sender,
	AllSenders,
	Date,
	AnyDate,
	ResetDate,
	Searching,
	NoResults,
	Failed,
	More,
	LocalCopy,
	Revision,
	OpenMessage,
	OpenAttachment,
};

[[nodiscard]] inline QString ArchiveText(ArchivePhrase phrase) {
	const auto russian = Ayu::UseRussian();
	switch (phrase) {
	case ArchivePhrase::Search:
		return russian ? u"Поиск в архиве"_q : u"Search archive"_q;
	case ArchivePhrase::SearchChat:
		return russian ? u"Поиск в архиве этого чата"_q : u"Search this chat’s archive"_q;
	case ArchivePhrase::Text:
		return russian ? u"Текст сообщения"_q : u"Message text"_q;
	case ArchivePhrase::Sender:
		return russian ? u"Отправитель"_q : u"Sender"_q;
	case ArchivePhrase::AllSenders:
		return russian ? u"Все отправители"_q : u"All senders"_q;
	case ArchivePhrase::Date:
		return russian ? u"Дата"_q : u"Date"_q;
	case ArchivePhrase::AnyDate:
		return russian ? u"Любая дата"_q : u"Any date"_q;
	case ArchivePhrase::ResetDate:
		return russian ? u"Сбросить дату"_q : u"Reset date"_q;
	case ArchivePhrase::Searching:
		return russian ? u"Поиск…"_q : u"Searching…"_q;
	case ArchivePhrase::NoResults:
		return russian ? u"Ничего не найдено"_q : u"No results"_q;
	case ArchivePhrase::Failed:
		return russian ? u"Не удалось прочитать архив. Попробуйте ещё раз."_q : u"Could not read the archive. Please try again."_q;
	case ArchivePhrase::More:
		return russian ? u"Показать ещё"_q : u"Show more"_q;
	case ArchivePhrase::LocalCopy:
		return russian ? u"Локальная копия"_q : u"Local copy"_q;
	case ArchivePhrase::Revision:
		return russian ? u"Предыдущая версия"_q : u"Previous version"_q;
	case ArchivePhrase::OpenMessage:
		return russian ? u"Открыть сообщение в чате"_q : u"Open message in chat"_q;
	case ArchivePhrase::OpenAttachment:
		return russian ? u"Показать в папке"_q : u"Show in folder"_q;
	}
	Unexpected("Unknown archive phrase");
}

[[nodiscard]] inline rpl::producer<QString> ArchiveTextValue(
		ArchivePhrase phrase) {
	return rpl::single(rpl::empty_value()) | rpl::then(
		Lang::GetInstance().updated()
	) | rpl::map([=] {
		return ArchiveText(phrase);
	});
}

} // namespace Ayu
