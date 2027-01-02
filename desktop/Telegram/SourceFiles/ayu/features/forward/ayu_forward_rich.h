// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#pragma once

#include "api/api_common.h"
#include "base/weak_ptr.h"
#include "history/history_item.h"
#include "main/main_session.h"

namespace AyuForward {

// Runs on a worker thread.
bool forwardRichMessage(
	const base::weak_ptr<Main::Session> &session,
	FullMsgId itemId,
	const Api::SendAction &action,
	Fn<bool()> cancelled = nullptr);

} // namespace AyuForward
