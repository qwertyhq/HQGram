#import <AppKit/AppKit.h>

#include <cerrno>
#include <chrono>
#include <csignal>
#include <cstdlib>
#include <thread>
#include <string>
#include <mach-o/dyld.h>
#include <limits.h>
#include <unistd.h>

namespace {

bool Run(NSString *program, NSArray<NSString*> *arguments) {
	auto task = [[NSTask alloc] init];
	task.executableURL = [NSURL fileURLWithPath:program];
	task.arguments = arguments;
	task.standardOutput = [NSFileHandle fileHandleWithNullDevice];
	task.standardError = [NSFileHandle fileHandleWithNullDevice];
	if (![task launchAndReturnError:nil]) {
		return false;
	}
	[task waitUntilExit];
	return task.terminationStatus == 0;
}

bool PlainDirectory(NSString *path) {
	const auto attributes = [[NSFileManager defaultManager]
		attributesOfItemAtPath:path error:nil];
	return [attributes[NSFileType] isEqualToString:NSFileTypeDirectory];
}

bool ValidBundle(NSString *path, NSString *build) {
	if (!PlainDirectory(path)) {
		return false;
	}
	const auto info = [NSDictionary dictionaryWithContentsOfFile:
		[path stringByAppendingPathComponent:@"Contents/Info.plist"]];
	return [info[@"CFBundleIdentifier"] isEqualToString:@"com.hqgram.desktop"]
		&& [info[@"CFBundleVersion"] isEqualToString:build]
		&& Run(@"/usr/bin/codesign", @[@"--verify", @"--deep", @"--strict", path]);
}

NSString *Canonical(NSString *path) {
	if (!path) {
		return nil;
	}
	char resolved[PATH_MAX];
	return realpath(path.fileSystemRepresentation, resolved)
		? [NSString stringWithUTF8String:resolved]
		: nil;
}

bool Alive(pid_t pid) {
	return kill(pid, 0) == 0 || errno == EPERM;
}

// Launch Services keeps listing an application for a while after its process
// is gone, so only live processes other than the closing parent count.
bool OtherInstance(NSString *target, pid_t ignored) {
	for (NSRunningApplication *app in [[NSWorkspace sharedWorkspace] runningApplications]) {
		const auto pid = app.processIdentifier;
		if (pid > 0
			&& pid != ignored
			&& Alive(pid)
			&& [Canonical(app.bundleURL.path) isEqualToString:target]) {
			return true;
		}
	}
	return false;
}

NSString *OwnTarget() {
	auto size = uint32_t(PATH_MAX);
	auto buffer = std::string(size, '\0');
	if (_NSGetExecutablePath(buffer.data(), &size) != 0) {
		buffer.resize(size);
		if (_NSGetExecutablePath(buffer.data(), &size) != 0) {
			return nil;
		}
	}
	const auto path = Canonical([NSString stringWithUTF8String:buffer.data()]);
	const auto suffix = @"/Contents/Helpers/HQGramUpdater";
	return [path hasSuffix:suffix]
		? [path substringToIndex:path.length - suffix.length]
		: nil;
}

bool Stop(NSRunningApplication *app) {
	[app terminate];
	for (auto i = 0; i != 50 && !app.terminated; ++i) {
		std::this_thread::sleep_for(std::chrono::milliseconds(100));
	}
	if (!app.terminated) {
		[app forceTerminate];
		for (auto i = 0; i != 50 && !app.terminated; ++i) {
			std::this_thread::sleep_for(std::chrono::milliseconds(100));
		}
	}
	return app.terminated;
}

bool Launch(NSString *path, NSArray<NSString*> *arguments, NSString *ready = nil) {
	const auto environment = [[NSMutableDictionary<NSString*, NSString*> alloc]
		initWithDictionary:[[NSProcessInfo processInfo] environment]];
	[environment removeObjectForKey:@"HQGRAM_UPDATE_READY"];
	if (ready) {
		environment[@"HQGRAM_UPDATE_READY"] = ready;
	}
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
	NSDictionary *configuration = @{
		NSWorkspaceLaunchConfigurationArguments: arguments,
		NSWorkspaceLaunchConfigurationEnvironment: environment,
	};
	auto app = [[NSWorkspace sharedWorkspace]
		launchApplicationAtURL:[NSURL fileURLWithPath:path]
		options:NSWorkspaceLaunchNewInstance | NSWorkspaceLaunchWithoutActivation
		configuration:configuration
		error:nil];
#pragma clang diagnostic pop
	if (!app) {
		return false;
	}
	for (auto i = 0; i != (ready ? 900 : 30); ++i) {
		if (app.terminated) {
			return false;
		}
		if (ready) {
			const auto content = [NSString stringWithContentsOfFile:ready
				encoding:NSUTF8StringEncoding error:nil];
			if (content.intValue == app.processIdentifier) {
				return true;
			}
		}
		std::this_thread::sleep_for(std::chrono::milliseconds(100));
	}
	if (ready) {
		Stop(app);
		return false;
	}
	return !app.terminated;
}

bool Move(NSString *from, NSString *to) {
	return [[NSFileManager defaultManager] moveItemAtPath:from toPath:to error:nil];
}

void Remove(NSString *path) {
	[[NSFileManager defaultManager] removeItemAtPath:path error:nil];
}

int Replace(pid_t parent, NSString *target, NSString *root,
		NSString *build, NSArray<NSString*> *arguments) {
	const auto staged = [root stringByAppendingPathComponent:@"New.app"];
	const auto previous = [root stringByAppendingPathComponent:@"Previous.app"];
	if (parent <= 1
		|| ![target isEqualToString:OwnTarget()]
		|| ![target isAbsolutePath]
		|| ![root isAbsolutePath]
		|| ![target isEqualToString:Canonical(target)]
		|| ![[target stringByDeletingLastPathComponent]
			isEqualToString:[root stringByDeletingLastPathComponent]]
		|| ![[root lastPathComponent] hasPrefix:@".hqgram-update-"]
		|| ![root isEqualToString:Canonical(root)]
		|| !PlainDirectory(root)
		|| !PlainDirectory(target)
		|| [[NSFileManager defaultManager] fileExistsAtPath:previous]) {
		return 2;
	}
	if (OtherInstance(target, parent)) {
		Remove(root);
		return 3;
	}
	for (auto i = 0; Alive(parent); ++i) {
		if (i == 3000) {
			Remove(root);
			return 4;
		}
		std::this_thread::sleep_for(std::chrono::milliseconds(200));
	}
	if (OtherInstance(target, parent)) {
		Remove(root);
		return 3;
	}
	const auto installed = [NSDictionary dictionaryWithContentsOfFile:
		[target stringByAppendingPathComponent:@"Contents/Info.plist"]];
	if ([installed[@"CFBundleVersion"] longLongValue] >= build.longLongValue) {
		Launch(target, arguments);
		Remove(root);
		return 5;
	}
	if (!ValidBundle(staged, build) || !Move(target, previous)) {
		Launch(target, arguments);
		Remove(root);
		return 5;
	}
	if (Move(staged, target)
		&& Launch(target, arguments, [root stringByAppendingPathComponent:@"ready"])) {
		Remove(root);
		return 0;
	}
	if (OtherInstance(target, -1)) {
		return 6;
	}
	if ([[NSFileManager defaultManager] fileExistsAtPath:target]) {
		if (!Move(target, [root stringByAppendingPathComponent:@"Failed.app"])) {
			Launch(previous, arguments);
			return 6;
		}
	}
	if (Move(previous, target)) {
		const auto launched = Launch(target, arguments);
		Remove(root);
		return launched ? 7 : 8;
	}
	Launch(previous, arguments);
	return 6;
}

} // namespace

int main(int argc, char *argv[]) {
	@autoreleasepool {
		if (argc < 5) {
			return 2;
		}
		const auto arguments = [[NSMutableArray<NSString*> alloc] init];
		for (auto i = 5; i != argc; ++i) {
			[arguments addObject:[NSString stringWithUTF8String:argv[i]]];
		}
		return Replace(
			pid_t(strtol(argv[1], nullptr, 10)),
			[NSString stringWithUTF8String:argv[2]],
			[NSString stringWithUTF8String:argv[3]],
			[NSString stringWithUTF8String:argv[4]],
			arguments);
	}
}
