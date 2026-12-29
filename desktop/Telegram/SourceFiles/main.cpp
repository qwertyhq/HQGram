/*
This file is part of Telegram Desktop,
the official desktop application for the Telegram messaging service.

For license and copyright information please follow this link:
https://github.com/telegramdesktop/tdesktop/blob/master/LEGAL
*/
#include "core/launcher.h"

extern "C" {
#include <openssl/crypto.h>
} // extern "C"

#ifdef HQGRAM_PORTABLE_LINUX
// AyuGram includes
#include "ayu/hq_build.h"
#include "core/update_hq_deb.h"
#include "core/update_hq_linux.h"
#endif // HQGRAM_PORTABLE_LINUX


int main(int argc, char *argv[]) {
	// OpenSSL's own atexit handler runs OPENSSL_cleanup() on the main thread
	// and frees the library globals while detached background tasks can still
	// be inside OpenSSL, so an ordinary quit can fault on a worker thread.
	// Suppressing that registration leaves the library state alive until the
	// process exits, which is the trade we want: the OS reclaims it anyway.
	OPENSSL_init_crypto(OPENSSL_INIT_NO_ATEXIT, nullptr);

#ifdef HQGRAM_PORTABLE_LINUX
	using namespace Core::HQLinuxUpdate;
	if (const auto result = RunPackageInstaller(argc, argv, Ayu::kHQBuild)) {
		return *result;
	}
	if (const auto result = RunHelper(argc, argv, Ayu::kHQBuild)) {
		return *result;
	}
	if (!RegisterInstance(ExecutablePath())) {
		return 0;
	}
#endif // HQGRAM_PORTABLE_LINUX

	const auto result = [&] {
		const auto launcher = Core::Launcher::Create(argc, argv);
		return launcher ? launcher->exec() : 1;
	}();
#ifdef HQGRAM_PORTABLE_LINUX
	RestartPackageIfRequested();
#endif // HQGRAM_PORTABLE_LINUX
	return result;
}
