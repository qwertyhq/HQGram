#pragma once

#include <cstdint>
#include <map>
#include <set>
#include <utility>

namespace Ayu {

class StoryPrivacy final {
public:
	using Hidden = std::map<std::uint64_t, std::set<int>>;

	StoryPrivacy() = default;
	explicit StoryPrivacy(Hidden hidden) : _hidden(std::move(hidden)) {
	}

	bool remember(std::uint64_t peer, int id) {
		return peer && id > 0 && _hidden[peer].emplace(id).second;
	}

	[[nodiscard]] bool canRead(std::uint64_t peer, bool hidden) const {
		return !hidden && !_hidden.contains(peer);
	}

	[[nodiscard]] bool canView(
			std::uint64_t peer,
			int id,
			bool hidden) const {
		const auto i = _hidden.find(peer);
		return !hidden && (i == _hidden.end() || !i->second.contains(id));
	}

	[[nodiscard]] const Hidden &hidden() const {
		return _hidden;
	}

private:
	Hidden _hidden;

};

} // namespace Ayu
