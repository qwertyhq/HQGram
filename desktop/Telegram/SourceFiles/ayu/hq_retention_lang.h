#pragma once

#include "ayu/hq_lang.h"
#include <rpl/map.h>
#include <rpl/producer.h>
#include <rpl/then.h>

namespace Ayu::Archive {

enum class ArchivePhrase {
	Title,
	Categories,
	Personal,
	Groups,
	Channels,
	Bots,
	ChatSettings,
	ChatExplanation,
	Default,
	Enabled,
	Disabled,
	Limit,
	Unlimited,
	Usage,
	Calculating,
	TextsKept,
	Metadata,
	Attachments,
	HqbUnavailable,
	Search,
	Close,
	Clear,
	ClearConfirm,
};

[[nodiscard]] inline QString Text(ArchivePhrase phrase) {
	const auto russian = Ayu::UseRussian();
	switch (phrase) {
	case ArchivePhrase::Title:
		return russian ? u"Архив"_q : u"Archive"_q;
	case ArchivePhrase::Categories:
		return russian ? u"Что сохранять"_q : u"What to save"_q;
	case ArchivePhrase::Personal:
		return russian ? u"Личные чаты"_q : u"Private chats"_q;
	case ArchivePhrase::Groups:
		return russian ? u"Группы"_q : u"Groups"_q;
	case ArchivePhrase::Channels:
		return russian ? u"Каналы"_q : u"Channels"_q;
	case ArchivePhrase::Bots:
		return russian ? u"Боты"_q : u"Bots"_q;
	case ArchivePhrase::ChatSettings:
		return russian ? u"Сохранение в архив"_q : u"Archive saving"_q;
	case ArchivePhrase::ChatExplanation:
		return russian
			? u"Индивидуальное правило важнее категорий и общих переключателей сохранения. Настройка действует только в этом аккаунте."_q
			: u"The chat rule overrides categories and global saving switches. It applies only to this account."_q;
	case ArchivePhrase::Default:
		return russian ? u"По умолчанию"_q : u"Default"_q;
	case ArchivePhrase::Enabled:
		return russian ? u"Сохранять этот чат"_q : u"Save this chat"_q;
	case ArchivePhrase::Disabled:
		return russian ? u"Не сохранять этот чат"_q : u"Do not save this chat"_q;
	case ArchivePhrase::Limit:
		return russian ? u"Предел вложений"_q : u"Attachment limit"_q;
	case ArchivePhrase::Unlimited:
		return russian ? u"Без ограничений"_q : u"Unlimited"_q;
	case ArchivePhrase::Usage:
		return russian ? u"Размер архива"_q : u"Archive size"_q;
	case ArchivePhrase::Calculating:
		return russian ? u"Подсчёт…"_q : u"Calculating…"_q;
	case ArchivePhrase::TextsKept:
		return russian
			? u"При превышении предела удаляются самые старые копии вложений. Тексты сохраняются без ограничений. Из сети специально для архива ничего не загружается."_q
			: u"The oldest attachment copies are removed when the limit is reached. Texts are kept without a limit. The archive never downloads files from the network."_q;
	case ArchivePhrase::Metadata:
		return russian
			? u"Тексты и данные всех аккаунтов"_q
			: u"Texts and data for all accounts"_q;
	case ArchivePhrase::Attachments:
		return russian
			? u"Вложения этого аккаунта"_q
			: u"Attachments for this account"_q;
	case ArchivePhrase::HqbUnavailable:
		return russian
			? u"Экспорт и импорт HQB пока недоступны. Архив Desktop сохраняет неполные данные сообщения, поэтому перенос на Android может потерять содержимое."_q
			: u"HQB export and import are currently unavailable. The Desktop archive stores partial message data, so transferring it to Android could lose content."_q;
	case ArchivePhrase::Search:
		return russian ? u"Поиск в архиве"_q : u"Search archive"_q;
	case ArchivePhrase::Clear:
		return russian ? u"Очистить архив"_q : u"Clear archive"_q;
	case ArchivePhrase::ClearConfirm:
		return russian
			? u"Удалить сохранённые сообщения, правки и копии вложений этого аккаунта?"_q
			: u"Delete archived messages, revisions and attachment copies for this account?"_q;
	case ArchivePhrase::Close:
		return russian ? u"Закрыть"_q : u"Close"_q;
	}
	Unexpected("Unknown archive phrase");
}

[[nodiscard]] inline rpl::producer<QString> TextValue(ArchivePhrase phrase) {
	return rpl::single(rpl::empty)
		| rpl::then(Lang::GetInstance().updated())
		| rpl::map([=] { return Text(phrase); });
}

} // namespace Ayu::Archive
