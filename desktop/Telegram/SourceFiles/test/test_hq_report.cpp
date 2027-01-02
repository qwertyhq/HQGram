#include "ayu/report/hq_report_data.h"
#include "ayu/report/hq_report_native.h"

#include <QtCore/QCoreApplication>
#include <QtCore/QDateTime>
#include <QtCore/QDir>
#include <QtCore/QFile>
#include <QtCore/QTemporaryDir>
#include <iostream>

namespace {

using namespace HqReport;
using namespace Qt::StringLiterals;

int Checks = 0;
int Failed = 0;

void Check(bool ok, const char *name) {
	++Checks;
	if (!ok) {
		std::cerr << "FAIL " << name << '\n';
		++Failed;
	}
}

void Put(const QString &path, const QByteArray &bytes) {
	auto file = QFile(path);
	Check(file.open(QIODevice::WriteOnly) && file.write(bytes) == bytes.size(), "fixture");
}

void Privacy() {
	for (const auto secret : {
		"12345", "991234567890", "+7 (999) 111-22-33",
		"/Users/john/private", "C:\\Users\\John Doe\\Desktop", "\\\\server\\home",
		"https://host.example/a?q=secret", "example.org", "foo@bar.net",
		"192.168.1.51:3128", "[2001:db8::1]:80", "2001:db8::1234",
		"\"private message\"", "'private message'", "«private message»",
		"“private message”", "abcdefghijklmnopqrstuvwxyz0123456789",
	}) {
		Check(Cleaner::Clean(QString::fromUtf8(secret)) == u"<…>"_s, secret);
	}
	Check(Cleaner::Clean(u"Main::open(42)"_s) == u"Main::open(42)"_s, "function");
	Check(Cleaner::Clean(u"App::add(42)"_s) == u"App::add(42)"_s, "qualified symbol");
}

void Incidents(const QString &dir) {
	const auto now = QDateTime::currentMSecsSinceEpoch();
	const auto run = Run{ now - 60000, 23 };
	Check(!BeginRun(dir, run).started, "first launch");
	Check(BeginRun(dir, { now, 34 }).pid == 23, "unclean shutdown");
	EndRun(dir);
	Check(!BeginRun(dir, { now, 45 }).started, "normal restart");
	EndRun(dir);
	Put(dir + u"/running"_s, "broken");
	Check(!BeginRun(dir, run).started, "malformed marker");
	EndRun(dir);
	const auto date = QDateTime::fromString(u"2026-05-03T09:00:00Z"_s,
		Qt::ISODate).toMSecsSinceEpoch();
	const auto previous = Run{ date - 5000, 23 };
	const auto ips = QByteArray(R"json({"bundleID":"com.hqgram.desktop","app_name":"HQGram"}
{
"procName":"HQGram","pid":23,"captureTime":"2026-05-03 12:00:00.1234 +0300",
"exception":{"type":"EXC_BAD_ACCESS","signal":"SIGSEGV","codes":"private"},
"procPath":"/Users/private","faultingThread":1,
"threads":[{"frames":[{"symbol":"private","imageIndex":0,"imageOffset":10}]},
{"queue":"private","frames":[{"imageIndex":0,"imageOffset":42,"symbol":"Main::run()"},
{"imageIndex":1,"imageOffset":10,"symbol":"fn(\"private\")"},
{"imageIndex":2,"imageOffset":13,"symbol":"private"}]}],
"usedImages":[{"name":"HQGram","path":"private"},{"name":"libsystem.dylib"}]
})json");
	const auto record = ParseIps(ips, previous);
	Check(record.time == date + 123, "capture with time zone");
	Check(record.details.contains(u"EXC_BAD_ACCESS SIGSEGV, thread 1"_s)
		&& record.details.contains(u"HQGram + 0x2a Main::run()"_s), "faulting frames");
	Check(!record.details.contains(u"private"_s), "no private metadata");
	const auto triggered = QByteArray(ips).replace("\"faultingThread\":1,", "")
		.replace("\"queue\":\"private\"", "\"triggered\":true");
	Check(ParseIps(triggered, previous).details == record.details, "triggered thread");
	Check(!ParseIps(ips, { date + 500, 23 }).time, "older than launch");
	Check(!ParseIps(ips, { previous.started, 24 }).time, "wrong pid");
	Check(!ParseIps(QByteArray(ips).replace("HQGram", "Other"), previous).time,
		"wrong process");
	Check(!ParseIps(QByteArray(ips).replace("com.hqgram", "other"), previous).time,
		"wrong bundle");
	Check(!ParseIps(ips.left(90), previous).time, "incomplete ips");
	Put(dir + u"/Other.ips"_s, ips);
	Check(!FindIps(dir, previous).time, "only HQGram ips");
	Put(dir + u"/HQGram-test.ips"_s, ips);
	Check(FindIps(dir, previous).time == record.time, "find own ips");
}

void NativeChecks(const QString &dir) {
	const auto path = dir + u"/native"_s;
	for (const auto kind : {
		"SIGSEGV", "SIGABRT", "SIGBUS", "SIGILL", "SIGFPE", "Windows exception 0xc0000005",
	}) {
		const auto bytes = QByteArray("HQGRAM-NATIVE-1\nKind: ") + kind
			+ "\nThread: main\nFrames:\nHQGram + 0x2a\n";
		Put(path, bytes);
		Check(ReadNativeCrash(path).contains(QString::fromLatin1(kind)), kind);
	}
	const auto start = QByteArray("HQGRAM-NATIVE-1\nKind: SIGABRT\nThread: worker\nFrames:\n");
	Put(path, start + "libc.so.6 + 0xff\nHQGram.exe + 0xf\nkernel32.dll + 0xa\n");
	Check(ReadNativeCrash(path).contains(u"kernel32.dll"_s), "system modules");
	for (const auto bad : {
		"/Users/private + 0xff\n", "https://example.org + 0xff\n", "data: text\n",
		"HQGram + 0xff", "HQGram + 0x12\nuser\n", "example.org + 0xff\n",
		"a123456789.dll + 0x2\n", "abcdefghijklmnopqrstuvwxyz.so + 0xf\n",
	}) {
		Put(path, start + bad);
		Check(ReadNativeCrash(path).isEmpty(), bad);
	}
	Put(path, start + QByteArray(8192, 'a'));
	Check(ReadNativeCrash(path).isEmpty(), "oversized native file");
}

void HistoryChecks(const QString &dir) {
	const auto now = QDateTime::currentMSecsSinceEpoch();
	auto records = QList<Record>();
	for (auto i = 0; i < 16; ++i) {
		records.push_back({ now - i, u"crash%1"_s.arg(i) });
		records.push_back({ now - i, u"hang%1"_s.arg(i), true });
	}
	Save(dir, records, now);
	const auto loaded = Load(dir, now);
	Check(loaded.size() == 15, "bounded history");
	const auto info = Info{
		.version = u"7.6.0"_s, .build = 1234, .baseVersion = u"7.6.0"_s,
		.scale = 150, .uptime = 65, .archive = true, .proxy = true,
	};
	const auto text = Compose(info, loaded);
	Check(text.contains(u"HQGram 7.6.0 (build 1234)"_s)
		&& text.contains(u"Scale: 150%"_s) && text.contains(u"Uptime: 65 s"_s)
		&& text.contains(u"Archive: yes"_s) && text.contains(u"Ghost mode: no"_s)
		&& text.contains(u"Proxy: yes"_s), "system and flags");
	Check(text.contains(u"crash4"_s) && !text.contains(u"crash5"_s)
		&& text.contains(u"hang9"_s) && !text.contains(u"hang10"_s), "5 and 10");
	Check(Load(dir, now + 31LL * 86400000).isEmpty() && Load(dir, now).isEmpty(),
		"expired records removed on disk");
	records = { { now, QString(80000, QChar(0x044f)) } };
	const auto huge = Compose(info, records);
	Check(huge.toUtf8().size() <= 65536 && !huge.contains(QChar::ReplacementCharacter),
		"UTF-8 limit");
	Save(dir, records, now);
	Check(Load(dir, now).front().details.toUtf8().size() <= 10240, "disk record cap");
	Check(RemoveHistory(dir) && Load(dir, now).isEmpty(), "delete history");
	Check(RemoveHistory(dir), "history already absent");
	Check(QDir(dir).mkpath(u"events.json/blocked"_s) && !RemoveHistory(dir),
		"failed removal is reported");
}

} // namespace

int main(int argc, char **argv) {
	auto app = QCoreApplication(argc, argv);
	auto temp = QTemporaryDir();
	if (!temp.isValid()) {
		return 1;
	}
	Privacy();
	Incidents(temp.path());
	NativeChecks(temp.path());
	HistoryChecks(temp.path());
	std::cout << Checks - Failed << '/' << Checks << " checks passed\n";
	return Failed ? 1 : 0;
}
