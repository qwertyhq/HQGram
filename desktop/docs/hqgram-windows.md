# HQGram 7.5.4 for Windows 10 and 11 x64

Use a short path without spaces. Install Git for Windows, Python 3.11 x64, Visual Studio 2026 Build Tools with MSVC v145 (14.51), Windows SDK 10.0.26100.0, Ninja and CMake 4.4.2. The MSVC resource scripts use the SDK winres.h. Preparation skips Breakpad dump_syms, so ATL and MFC are unnecessary.

For packaging, install [Inno Setup 7.1.1 x64](https://jrsoftware.org/isdl.php) for the current user. Verify the installer signature before running it. Put ISCC.exe on PATH or install under C:\TBuild\tools\Inno for the layout below.

## Build

In cmd.exe run each command separately and stop on error. Keep the same toolset for dependencies and the app.

```bat
call "%ProgramFiles(x86)%\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvarsall.bat" amd64 10.0.26100.0
set "PATH=%VSINSTALLDIR%Common7\IDE\CommonExtensions\Microsoft\CMake\Ninja;%PATH%"
echo %Platform% %VCToolsVersion% %WindowsSDKVersion%
where cl
where git
python --version
cmake --version
ninja --version
if not exist C:\TBuild mkdir C:\TBuild
cd /d C:\TBuild
git clone --branch main --recurse-submodules=desktop https://github.com/qwertyhq/HQGram.git
cd HQGram\desktop
python Telegram\build\hqgram_windows.py --jobs 16
```

Supply your own TELEGRAM_API_ID and TELEGRAM_API_HASH in the process environment or use the hidden prompts. Keep credentials out of commands and commits. The script passes them only to configuration. Keep the build tree private because generated files and the executable contain these values. Test credentials, the upstream updater and crash reports are disabled. The separate HQGram update check is controlled in HQGram Settings.

The script runs prepare.py silent and caches dependencies in ..\Libraries\win64 and ..\ThirdParty. Repeat after a failed stage to reuse completed work. Once preparation succeeds, build and package again from the same x64 prompt with

```bat
python Telegram\build\hqgram_windows.py --skip-prepare --jobs 16
```

Lower --jobs on machines with less memory. Use --build-only to skip packaging.

## Verify the installer

Compare the two hashes in cmd.exe. Substitute the current HQGram build number from `Telegram/SourceFiles/ayu/hq_build.h` for the example below.

```bat
certutil -hashfile out\HQGram-7.5.4-7540202-windows-x64-setup.exe SHA256
type out\HQGram-7.5.4-7540202-windows-x64-setup.exe.sha256
```

The unsigned English/Russian installer defaults to %APPDATA%\HQGram Desktop for the current user. For a manual reinstall or uninstall, close HQGram first. For an in-app update, confirm the restart after the download. Setup waits for HQGram to exit, updates the registered installation in place and relaunches it. Portable copies link to the release page. Keep its folder separate from Telegram and AyuGram. The installer includes HQGram.exe, modules\x64\TelegramWidgetHelper.exe and modules\x64\d3d\d3dcompiler_47.dll. Uninstall preserves %APPDATA%\HQGram\tdata.

Check the login QR, title, executable properties, tray icons, notifications and taskbar shortcuts. Launch the same copy twice and check it activates its own window. Registration for tg, ton and tonsite is manual in HQGram Settings.

## Prepare a desktop release on the signing Mac

Copy the completed installer to the Mac. The private key stays outside the repository on that machine. From the repository root, use a Python environment with dmgbuild on PATH and a signed arm64 bundle. Set RELEASE_TAG to the exact GitHub tag that will contain the files.

```sh
python3 Telegram/build/hqgram_release.py \
  --macos-app out/HQGram.app \
  --windows-installer out/HQGram-7.5.4-7540202-windows-x64-setup.exe \
  --tag "$RELEASE_TAG" --output out/desktop-release
```

Use `--macos-dmg` for an existing image. For a Mac-only release replace the Windows argument with `--macos-only`. Choose a new output directory each time. Verify both installers before signing. Keep the signed `hqgram-desktop.json`, installers and their checksums together in the latest release. Recreate the manifest when the tag or files change.
