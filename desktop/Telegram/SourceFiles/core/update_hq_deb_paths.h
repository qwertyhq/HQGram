#pragma once

namespace Core::HQLinuxUpdate {

inline constexpr auto kProgram = "/usr/lib/hqgram/HQGram";
inline constexpr auto kList = "/var/lib/dpkg/info/hqgram.list";
inline constexpr auto kStage = "/var/cache/hqgram-XXXXXX";
inline constexpr auto kPkexec = "/usr/bin/pkexec";
inline constexpr auto kApt = "/usr/bin/apt-get";
inline constexpr auto kDpkg = "/usr/bin/dpkg";
inline constexpr auto kFields = "/usr/bin/dpkg-deb";
inline constexpr auto kQuery = "/usr/bin/dpkg-query";

} // namespace Core::HQLinuxUpdate
