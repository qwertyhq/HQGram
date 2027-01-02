// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#pragma once

#include "history/history.h"
#include "history/history_item.h"

namespace AyuState {

void hide(not_null<HistoryItem*> item);
[[nodiscard]] bool isHidden(not_null<HistoryItem*> item);

} // namespace AyuState
