#include "ayu/report/hq_report_native.h"

#include "ayu/report/hq_report_data.h"

#include <QtCore/QFile>
#include <QtCore/QFileInfo>
#include <QtCore/QRegularExpression>
#include <QtCore/QSettings>
#include <QtCore/QStringList>
#include <atomic>
#include <cstdint>
#include <cstring>

#ifdef Q_OS_WIN
#include <windows.h>
#include <tlhelp32.h>
#elif defined Q_OS_MACOS
#include <mach/mach.h>
#include <sys/proc.h>
#include <sys/sysctl.h>
#include <unistd.h>
#else
#include <cerrno>
#include <csignal>
#include <fcntl.h>
#include <link.h>
#include <ucontext.h>
#if defined __linux__
#include <sys/syscall.h>
#endif
#include <unistd.h>
#endif

using namespace Qt::StringLiterals;

namespace HqReport {
namespace {

constexpr auto kMaxCrashSize = 8192;

#if !defined Q_OS_WIN && !defined Q_OS_MACOS
QString ReadText(const QString &path, int limit) {
	auto file = QFile(path);
	return file.open(QIODevice::ReadOnly)
		? QString::fromUtf8(file.read(limit)).trimmed()
		: QString();
}
#endif

QString SafeModel(QString model) {
	model = Cleaner::Clean(model);
	model.remove(QRegularExpression(u"[^a-zA-Z0-9 .,()_-]"_s));
	return model.left(80).trimmed();
}

QString MemoryText(quint64 total, quint64 available) {
	return u"%1 MiB total, %2 MiB available"_s.arg(total / (1024 * 1024))
		.arg(available / (1024 * 1024));
}

constexpr auto kMaxModuleName = 80;

QString ModuleName(const QString &name) {
	static const auto valid = QRegularExpression(
		uR"(^([a-zA-Z0-9_+-]+)(\.(?:dll|exe|so(?:\.\d{1,4})*))?$)"_s,
		QRegularExpression::CaseInsensitiveOption);
	const auto match = valid.match(name);
	return (match.hasMatch() && name.size() <= kMaxModuleName
		&& Cleaner::Clean(match.captured(1)) == match.captured(1))
		? name
		: u"module"_s;
}

#ifndef Q_OS_MACOS

constexpr auto kMaxModules = 512;

struct Module {
	uintptr_t base = 0;
	uintptr_t end = 0;
	char name[kMaxModuleName + 1] = {};
};

Module Modules[kMaxModules];
int ModuleCount = 0;

void SetModuleName(Module &module, const QString &name) {
	const auto bytes = ModuleName(name).toLatin1();
	std::memcpy(module.name, bytes.constData(), bytes.size() + 1);
}

struct Buffer {
	char bytes[kMaxCrashSize] = {};
	int size = 0;

	void append(const char *text) {
		while (*text && size != kMaxCrashSize) {
			bytes[size++] = *text++;
		}
	}

	void hex(uintptr_t value) {
		char digits[2 * sizeof(uintptr_t)] = {};
		auto count = 0;
		do {
			digits[count++] = "0123456789abcdef"[value & 15];
			value >>= 4;
		} while (value);
		append("0x");
		while (count && size != kMaxCrashSize) {
			bytes[size++] = digits[--count];
		}
	}

	void frame(uintptr_t address) {
		for (auto i = 0; i != ModuleCount; ++i) {
			const auto &module = Modules[i];
			if (address >= module.base && address < module.end) {
				append(module.name);
				append(" + ");
				hex(address - module.base);
				append("\n");
				return;
			}
		}
	}
};

Buffer CrashBuffer;

#ifdef Q_OS_WIN

std::atomic<HANDLE> CrashFile = INVALID_HANDLE_VALUE;
static_assert(std::atomic<HANDLE>::is_always_lock_free);
LPTOP_LEVEL_EXCEPTION_FILTER PreviousFilter = nullptr;
bool Installed = false;
DWORD MainThread = 0;

LONG WINAPI ExceptionFilter(EXCEPTION_POINTERS *exception) {
	const auto file = CrashFile.exchange(INVALID_HANDLE_VALUE);
	if (file != INVALID_HANDLE_VALUE) {
		auto &buffer = CrashBuffer;
		buffer.size = 0;
		buffer.append("HQGRAM-NATIVE-1\nKind: Windows exception ");
		buffer.hex(exception->ExceptionRecord->ExceptionCode);
		buffer.append(GetCurrentThreadId() == MainThread
			? "\nThread: main\nFrames:\n"
			: "\nThread: worker\nFrames:\n");
		buffer.frame(reinterpret_cast<uintptr_t>(
			exception->ExceptionRecord->ExceptionAddress));
		void *frames[40] = {};
		const auto count = RtlCaptureStackBackTrace(0, 40, frames, nullptr);
		for (auto i = USHORT(0); i != count; ++i) {
			buffer.frame(reinterpret_cast<uintptr_t>(frames[i]));
		}
		auto written = DWORD(0);
		WriteFile(file, buffer.bytes, buffer.size, &written, nullptr);
		CloseHandle(file);
	}
	return PreviousFilter ? PreviousFilter(exception) : EXCEPTION_CONTINUE_SEARCH;
}

void CollectModules() {
	ModuleCount = 0;
	const auto snapshot = CreateToolhelp32Snapshot(
		TH32CS_SNAPMODULE | TH32CS_SNAPMODULE32,
		GetCurrentProcessId());
	if (snapshot == INVALID_HANDLE_VALUE) {
		return;
	}
	auto entry = MODULEENTRY32W();
	entry.dwSize = sizeof(entry);
	if (Module32FirstW(snapshot, &entry)) {
		do {
			auto &module = Modules[ModuleCount++];
			module.base = reinterpret_cast<uintptr_t>(entry.modBaseAddr);
			module.end = module.base + entry.modBaseSize;
			SetModuleName(module, QString::fromWCharArray(entry.szModule));
		} while (ModuleCount != kMaxModules && Module32NextW(snapshot, &entry));
	}
	CloseHandle(snapshot);
}

#else

std::atomic<int> CrashFile = -1;
static_assert(std::atomic<int>::is_always_lock_free);
constexpr int Signals[] = { SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE };
struct sigaction PreviousActions[5] = {};
bool Installed[5] = {};
long MainThread = 0;
int FramePipe[2] = { -1, -1 };

int CollectModule(dl_phdr_info *info, size_t, void*) {
	if (ModuleCount == kMaxModules) {
		return 1;
	}
	auto &module = Modules[ModuleCount++];
	module.base = info->dlpi_addr;
	module.end = module.base;
	auto start = uintptr_t(-1);
	for (auto i = 0; i != info->dlpi_phnum; ++i) {
		const auto &header = info->dlpi_phdr[i];
		if (header.p_type == PT_LOAD) {
			const auto begin = module.base + header.p_vaddr;
			start = (begin < start) ? begin : start;
			const auto end = module.base + header.p_vaddr + header.p_memsz;
			module.end = (end > module.end) ? end : module.end;
		}
	}
	module.base = (start == uintptr_t(-1)) ? module.base : start;
	SetModuleName(module, *info->dlpi_name
		? QFileInfo(QFile::decodeName(info->dlpi_name)).fileName()
		: u"HQGram"_s);
	return 0;
}

uintptr_t ProgramCounter(void *context) {
#if defined __linux__ && defined __x86_64__
	return static_cast<ucontext_t*>(context)->uc_mcontext.gregs[REG_RIP];
#elif defined __linux__ && defined __i386__
	return static_cast<ucontext_t*>(context)->uc_mcontext.gregs[REG_EIP];
#elif defined __linux__ && defined __aarch64__
	return static_cast<ucontext_t*>(context)->uc_mcontext.pc;
#elif defined __linux__ && defined __arm__
	return static_cast<ucontext_t*>(context)->uc_mcontext.arm_pc;
#elif defined __FreeBSD__ && defined __x86_64__
	return static_cast<ucontext_t*>(context)->uc_mcontext.mc_rip;
#else
	return 0;
#endif
}

uintptr_t LinkRegister(void *context) {
#if defined __linux__ && defined __aarch64__
	return static_cast<ucontext_t*>(context)->uc_mcontext.regs[30];
#elif defined __linux__ && defined __arm__
	return static_cast<ucontext_t*>(context)->uc_mcontext.arm_lr;
#else
	return 0;
#endif
}

void AppendFrames(Buffer &buffer, void *context) {
	buffer.frame(ProgramCounter(context));
	buffer.frame(LinkRegister(context));
#ifdef __linux__
	const auto &registers = static_cast<ucontext_t*>(context)->uc_mcontext;
#if defined __x86_64__
	auto frame = uintptr_t(registers.gregs[REG_RBP]);
	const auto stack = uintptr_t(registers.gregs[REG_RSP]);
#elif defined __i386__
	auto frame = uintptr_t(registers.gregs[REG_EBP]);
	const auto stack = uintptr_t(registers.gregs[REG_ESP]);
#elif defined __aarch64__
	auto frame = uintptr_t(registers.regs[29]);
	const auto stack = uintptr_t(registers.sp);
#else
	auto frame = uintptr_t(0);
	const auto stack = uintptr_t(0);
#endif
	for (auto i = 0; i < 40 && frame && frame - stack < 8 * 1024 * 1024; ++i) {
		// Let the kernel reject an unreadable frame without faulting again.
		uintptr_t pair[2] = {};
		if (frame % alignof(uintptr_t)
			|| write(FramePipe[1], reinterpret_cast<const void*>(frame),
				sizeof(pair)) != sizeof(pair)
			|| read(FramePipe[0], pair, sizeof(pair)) != sizeof(pair)) {
			break;
		}
		buffer.frame(pair[1]);
		if (pair[0] <= frame) {
			break;
		}
		frame = pair[0];
	}
#endif
}

void SignalHandler(int signal, siginfo_t*, void *context) {
	const auto file = CrashFile.exchange(-1);
	if (file >= 0) {
		auto &buffer = CrashBuffer;
		buffer.size = 0;
		buffer.append("HQGRAM-NATIVE-1\nKind: ");
		buffer.append(signal == SIGSEGV ? "SIGSEGV"
			: signal == SIGABRT ? "SIGABRT"
			: signal == SIGBUS ? "SIGBUS"
			: signal == SIGILL ? "SIGILL" : "SIGFPE");
#if defined __linux__ && defined SYS_gettid
		buffer.append(syscall(SYS_gettid) == MainThread
			? "\nThread: main\nFrames:\n"
			: "\nThread: worker\nFrames:\n");
#else
		buffer.append("\nThread: native\nFrames:\n");
#endif
		AppendFrames(buffer, context);
		auto offset = 0;
		while (offset != buffer.size) {
			const auto written = write(
				file, buffer.bytes + offset, buffer.size - offset);
			if (written > 0) {
				offset += written;
			} else if (written < 0 && errno == EINTR) {
				continue;
			} else {
				break;
			}
		}
		close(file);
	}
	for (auto i = 0; i != 5; ++i) {
		if (Signals[i] == signal) {
			sigaction(signal, &PreviousActions[i], nullptr);
			break;
		}
	}
	raise(signal);
}

#endif
#endif

} // namespace

void InstallHandler(const QString &path) {
#ifdef Q_OS_WIN
	RemoveHandler();
	CollectModules();
	MainThread = GetCurrentThreadId();
	const auto file = CreateFileW(
		reinterpret_cast<LPCWSTR>(path.utf16()),
		GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_DELETE,
		nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_HIDDEN, nullptr);
	if (file != INVALID_HANDLE_VALUE) {
		CrashFile.store(file);
		PreviousFilter = SetUnhandledExceptionFilter(ExceptionFilter);
		Installed = true;
	}
#elif !defined Q_OS_MACOS
	RemoveHandler();
	ModuleCount = 0;
	dl_iterate_phdr(CollectModule, nullptr);
#if defined __linux__ && defined SYS_gettid
	MainThread = syscall(SYS_gettid);
#endif
	const auto file = open(QFile::encodeName(path).constData(),
		O_CREAT | O_WRONLY | O_TRUNC | O_CLOEXEC | O_NOFOLLOW, 0600);
	if (file < 0) {
		return;
	}
#ifdef __linux__
	if (pipe2(FramePipe, O_CLOEXEC | O_NONBLOCK) < 0) {
		FramePipe[0] = FramePipe[1] = -1;
	}
#endif
	CrashFile.store(file);
	struct sigaction action = {};
	action.sa_sigaction = SignalHandler;
	action.sa_flags = SA_SIGINFO;
	sigemptyset(&action.sa_mask);
	for (const auto signal : Signals) {
		sigaddset(&action.sa_mask, signal);
	}
	for (auto i = 0; i != 5; ++i) {
		Installed[i] = (sigaction(Signals[i], &action, &PreviousActions[i]) == 0);
	}
#endif
}

void RemoveHandler() {
#ifdef Q_OS_WIN
	if (Installed) {
		SetUnhandledExceptionFilter(PreviousFilter);
		Installed = false;
	}
	const auto file = CrashFile.exchange(INVALID_HANDLE_VALUE);
	if (file != INVALID_HANDLE_VALUE) {
		CloseHandle(file);
	}
#elif !defined Q_OS_MACOS
	for (auto i = 0; i != 5; ++i) {
		if (Installed[i]) {
			sigaction(Signals[i], &PreviousActions[i], nullptr);
			Installed[i] = false;
		}
	}
	const auto file = CrashFile.exchange(-1);
	if (file >= 0) {
		close(file);
		for (auto &end : FramePipe) {
			if (end >= 0) {
				close(end);
				end = -1;
			}
		}
	}
#endif
}

QString ReadNativeCrash(const QString &path) {
	auto file = QFile(path);
	if (!file.open(QIODevice::ReadOnly) || file.size() > kMaxCrashSize) {
		return {};
	}
	const auto bytes = file.read(kMaxCrashSize);
	const auto lines = QString::fromLatin1(bytes).split('\n');
	if (lines.size() < 5 || lines[0] != u"HQGRAM-NATIVE-1"_s
		|| (lines[2] != u"Thread: main"_s
			&& lines[2] != u"Thread: worker"_s
			&& lines[2] != u"Thread: native"_s)
		|| lines[3] != u"Frames:"_s
		|| !lines.back().isEmpty()) {
		return {};
	}
	const auto kind = QRegularExpression(
		u"^Kind: (SIG(SEGV|ABRT|BUS|ILL|FPE)|Windows exception 0x[0-9a-f]{1,8})$"_s);
	const auto frame = QRegularExpression(
		u"^([A-Za-z0-9_.+-]{1,80}) \\+ 0x[0-9a-f]{1,16}$"_s);
	if (!kind.match(lines[1]).hasMatch() || lines.size() > 65) {
		return {};
	}
	for (auto i = 4; i + 1 < lines.size(); ++i) {
		const auto match = frame.match(lines[i]);
		if (!match.hasMatch() || ModuleName(match.captured(1)) != match.captured(1)) {
			return {};
		}
	}
	return lines.mid(1).join('\n');
}

QString MachineModel() {
#ifdef Q_OS_WIN
	auto settings = QSettings(
		u"HKEY_LOCAL_MACHINE\\HARDWARE\\DESCRIPTION\\System\\BIOS"_s,
		QSettings::NativeFormat);
	return SafeModel(settings.value(u"SystemProductName"_s).toString());
#elif defined Q_OS_MACOS
	char model[128] = {};
	auto length = sizeof(model) - 1;
	return !sysctlbyname("hw.model", model, &length, nullptr, 0)
		? SafeModel(QString::fromLatin1(model)) : QString();
#else
	return SafeModel(ReadText(
		u"/sys/devices/virtual/dmi/id/product_name"_s, 256));
#endif
}

QString MemoryInfo() {
#ifdef Q_OS_WIN
	auto status = MEMORYSTATUSEX();
	status.dwLength = sizeof(status);
	return GlobalMemoryStatusEx(&status)
		? MemoryText(status.ullTotalPhys, status.ullAvailPhys)
		: u"Unavailable"_s;
#elif defined Q_OS_MACOS
	auto total = quint64(0);
	auto length = sizeof(total);
	if (sysctlbyname("hw.memsize", &total, &length, nullptr, 0)) {
		return u"Unavailable"_s;
	}
	auto statistics = vm_statistics64_data_t();
	auto count = mach_msg_type_number_t(HOST_VM_INFO64_COUNT);
	auto pageSize = vm_size_t(0);
	const auto host = mach_host_self();
	const auto pagesResult = host_page_size(host, &pageSize);
	const auto statisticsResult = host_statistics64(host, HOST_VM_INFO64,
		reinterpret_cast<host_info64_t>(&statistics), &count);
	mach_port_deallocate(mach_task_self(), host);
	if (pagesResult != KERN_SUCCESS || statisticsResult != KERN_SUCCESS) {
		return u"Unavailable"_s;
	}
	const auto available = quint64(statistics.free_count
		+ statistics.inactive_count) * pageSize;
	return MemoryText(total, available);
#else
	const auto text = ReadText(u"/proc/meminfo"_s, 8192);
	auto total = quint64(0);
	auto available = quint64(0);
	for (const auto &line : text.split('\n')) {
		const auto parts = line.simplified().split(' ');
		if (parts.size() >= 2 && parts[0] == u"MemTotal:"_s) {
			total = parts[1].toULongLong() * 1024;
		} else if (parts.size() >= 2 && parts[0] == u"MemAvailable:"_s) {
			available = parts[1].toULongLong() * 1024;
		}
	}
	return total ? MemoryText(total, available) : u"Unavailable"_s;
#endif
}

bool DebuggerAttached() {
#ifdef Q_OS_WIN
	return IsDebuggerPresent();
#elif defined Q_OS_MACOS
	int query[] = { CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid() };
	auto info = kinfo_proc();
	auto length = sizeof(info);
	return !sysctl(query, 4, &info, &length, nullptr, 0)
		&& (info.kp_proc.p_flag & P_TRACED);
#else
	const auto text = ReadText(u"/proc/self/status"_s, 8192);
	for (const auto &line : text.split('\n')) {
		if (line.startsWith(u"TracerPid:"_s)) {
			return line.mid(10).trimmed().toULongLong() != 0;
		}
	}
	return false;
#endif
}

} // namespace HqReport
