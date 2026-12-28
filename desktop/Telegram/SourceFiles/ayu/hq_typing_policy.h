#pragma once

#include <cstddef>
#include <cstdint>
#include <map>

namespace AyuTyping {

enum class Action { Off, Typing, Voice, Round, Sticker };
enum class Duration { QuarterHour, Hour, UntilOff };

inline constexpr auto kInterval = std::int64_t(5000);
inline constexpr auto kMaxChats = std::size_t(3);

struct Entry {
	Action action = Action::Off;
	Duration duration = Duration::Hour;
	std::int64_t until = 0;
};

class Policy final {
public:
	bool set(
			std::uint64_t id,
			Action action,
			Duration duration,
			std::int64_t now) {
		if (action < Action::Off || action > Action::Sticker
			|| duration < Duration::QuarterHour || duration > Duration::UntilOff) {
			return false;
		}
		if (action == Action::Off) {
			stop(id);
			return true;
		}
		if (!_entries.contains(id) && _entries.size() >= kMaxChats) {
			return false;
		}
		_entries[id] = {
			action,
			duration,
			(duration == Duration::UntilOff)
				? 0
				: now + ((duration == Duration::Hour) ? 3600000 : 900000),
		};
		return true;
	}

	[[nodiscard]] const Entry *get(std::uint64_t id) const {
		const auto i = _entries.find(id);
		return (i == _entries.end()) ? nullptr : &i->second;
	}

	[[nodiscard]] const std::map<std::uint64_t, Entry> &entries() const {
		return _entries;
	}

	[[nodiscard]] std::size_t size() const {
		return _entries.size();
	}

	[[nodiscard]] bool expired(std::uint64_t id, std::int64_t now) const {
		const auto entry = get(id);
		return entry && entry->until && entry->until <= now;
	}

	bool takeDue(std::uint64_t id, std::int64_t now) {
		if (!get(id) || expired(id, now)) {
			return false;
		}
		const auto i = _nextSend.find(id);
		if (i != _nextSend.end() && now < i->second) {
			return false;
		}
		_nextSend[id] = now + kInterval;
		return true;
	}

	void stop(std::uint64_t id) {
		_entries.erase(id);
	}

	void clear() {
		_entries.clear();
	}

private:
	std::map<std::uint64_t, Entry> _entries;
	std::map<std::uint64_t, std::int64_t> _nextSend;

};

} // namespace AyuTyping
