#define main PreviousVerificationTests
#include "previous_test_hq_update_verify.cpp"
#undef main

int main(int argc, char **argv) {
	const auto result = PreviousVerificationTests(argc, argv);
	if (result) {
		return result;
	}
	const auto key = Read(QString::fromLocal8Bit(argv[1]));
	const auto foreignKey = Read(QString::fromLocal8Bit(argv[2]));
	auto payload = Payload(7540500);
	payload["linux"] = Asset(u"HQGram-7.5.4-7540500-linux-x64.tar.xz"_s);
	payload["linux_deb"] = Asset(u"HQGram-7.5.4-7540500-linux-amd64.deb"_s);
	const auto envelope = Envelope(payload, key);
	for (const auto current : { 7540300, 7540400 }) {
		const auto manifest = VerifyHQManifest(envelope, current);
		Check(manifest && manifest->build == 7540500
			&& !manifest->macos.name.isEmpty()
			&& !manifest->windows.name.isEmpty(),
			"unchanged published verifier accepts the added Debian package");
		Check(!VerifyHQManifest(Envelope(payload, foreignKey), current),
			"new platform does not bypass the old signature check");
	}
	payload.remove("windows");
	Check(bool(VerifyHQManifest(Envelope(payload, key), 7540300)),
		"macOS and Linux manifest remains compatible");
	std::cout << "Previous verifier: " << (Total - Failed)
		<< '/' << Total << " checks passed\n";
	return Failed ? 1 : 0;
}
