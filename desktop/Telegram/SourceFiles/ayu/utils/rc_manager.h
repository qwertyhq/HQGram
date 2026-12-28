// This is the source code of AyuGram for Desktop.
//
// We do not and cannot prevent the use of our code,
// but be respectful and credit the original author.
//
// Copyright @Radolyn, 2026
#pragma once

#include "ayu/data/entities.h"

#include <unordered_map>
#include <unordered_set>

extern const std::unordered_set<ID> default_developers;
extern const std::unordered_set<ID> default_channels;

struct CustomBadge {
	EmojiStatusId emojiStatusId;
	QString text;
};

class RCManager final {
public:
	static const RCManager &getInstance() {
		static const auto instance = RCManager();
		return instance;
	}

	[[nodiscard]] const std::unordered_set<ID> &developers() const {
		return default_developers;
	}

	[[nodiscard]] const std::unordered_set<ID> &channels() const {
		return default_channels;
	}

	[[nodiscard]] const std::unordered_set<ID> &supporters() const {
		return _supporters;
	}

	[[nodiscard]] const std::unordered_set<ID> &supporterChannels() const {
		return _supporterChannels;
	}

	[[nodiscard]] auto supporterCustomBadges() const
	-> const std::unordered_map<ID, CustomBadge> & {
		return _customBadges;
	}

	[[nodiscard]] QString donateUsername() const {
		return _donateUsername;
	}

	[[nodiscard]] QString donateAmountUsd() const {
		return _donateAmountUsd;
	}

	[[nodiscard]] QString donateAmountTon() const {
		return _donateAmountTon;
	}

	[[nodiscard]] QString donateAmountRub() const {
		return _donateAmountRub;
	}

private:
	RCManager() = default;

	std::unordered_set<ID> _supporters = {};
	std::unordered_set<ID> _supporterChannels = {};
	std::unordered_map<ID, CustomBadge> _customBadges = {};

	QString _donateUsername = u"@ayugramOwner"_q;
	QString _donateAmountUsd = u"5.00"_q;
	QString _donateAmountTon = u"4.25"_q;
	QString _donateAmountRub = u"403"_q;

};
