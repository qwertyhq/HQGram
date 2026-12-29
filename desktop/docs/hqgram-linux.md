# HQGram 7.5.4 for Linux x86-64

The build runs in the official Telegram image, so the result needs only glibc 2.28 and the usual desktop libraries. An x86-64 computer with Docker, Python 3 and about 40 GB of free space is enough. Windows users can do the same inside WSL.

## Get the image

```sh
docker pull ghcr.io/telegramdesktop/tdesktop/centos_env:latest
docker tag ghcr.io/telegramdesktop/tdesktop/centos_env:latest tdesktop:centos_env
```

HQGram 7540400 was built with `centos_env@sha256:7580a4cdcc8196a6a1477298581a98e142ef88a9f4223e9fc8c8826864a9ae6e`.

## Build

```sh
git clone https://github.com/qwertyhq/HQGram.git && cd HQGram
git submodule update --init --recursive desktop
read -r -p 'api_id: ' TELEGRAM_API_ID; read -r -s -p 'api_hash: ' TELEGRAM_API_HASH
export TELEGRAM_API_ID TELEGRAM_API_HASH
bash desktop/Telegram/build/hqgram_linux.sh --jobs 6
```

Use [your own `api_id` and `api_hash`](https://core.telegram.org/api/obtaining_api_id). The Rust packages are downloaded first, without your keys. The build itself has no network, sees the sources read-only and its container is removed afterwards. Each job needs up to 2 GB of memory, lower `--jobs` if there is less.

The archive, its checksum and the `.deb` package appear in `desktop/out/hqgram-linux`. The program contains your `api_id` and `api_hash`, like any other Telegram client.

## Run

```sh
tar -xf HQGram-*-linux-x64.tar.xz
./HQGram/HQGram
```

Keep the program in a folder you can write to, otherwise it cannot update itself. Data is stored in `~/.local/share/HQGram`. HQGram opens `tg://` links only after you allow it in the settings.

## Package for Debian, Ubuntu and Linux Mint

```sh
sudo apt install ./HQGram-*-linux-amd64.deb
```

The package holds the same program as the archive. It installs to `/usr/lib/hqgram`, adds the `hqgram` command and the menu entry, and runs no scripts. Starting with build 7540500, HQGram downloads the signed release’s Debian package in the update window. Choose **Update** and enter an administrator password in the system prompt, or choose **Later** to keep the verified download. Cancelling the prompt leaves the update ready. HQGram restarts with the same working directory and startup flags. If a call, transfer or export starts during installation, restart manually when it finishes.

The package recommends `pkexec | policykit-1`. A graphical polkit agent must be running in the active desktop session. If the prompt is unavailable or a release has no Debian package, HQGram offers the download page. Older packages need one manual upgrade to build 7540500 or later.

The installed executable handles `-hqgram-install-package` before opening a profile. It copies the manifest and package into a private directory under `/var/cache`, verifies the signature, build, SHA-256 and package metadata, and runs `apt-get` with removals disabled (`dpkg --install` if apt is absent). It checks the installed version with `dpkg-query` and removes the temporary copies. The portable archive still uses its own updater.

The release script’s `--linux-archive` option builds a reproducible Debian package from the staged archive, writes both SHA-256 files and includes `linux` and `linux_deb` in the same signed manifest. To make a package from a finished archive:

```sh
python3 desktop/Telegram/build/hqgram_deb.py HQGram-7.5.4-7540500-linux-x64.tar.xz --output .
```

Outside of these systems the archive needs GTK 3 to be installed.

## Checks

```sh
python3 desktop/Telegram/build/test_hqgram_linux.py
python3 desktop/Telegram/build/test_hqgram_deb.py
python3 desktop/Telegram/SourceFiles/test/test_hq_linux_desktop.py
python3 desktop/Telegram/SourceFiles/test/test_hq_update_linux.py
```

Run `test_hq_update_linux.py` as root in an isolated Linux test environment to include the package tests. The small test executable uses a temporary key and temporary paths for the installed program, package tools and staging directory. It exercises file substitution, rejected inputs, lock contention, interruption and cleanup without installing a package. The graphical password prompt and an actual package upgrade require a desktop session.
