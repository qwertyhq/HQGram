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

The archive and its checksum appear in `desktop/out/hqgram-linux`. The program contains your `api_id` and `api_hash`, like any other Telegram client.

## Run

```sh
tar -xf HQGram-*-linux-x64.tar.xz
./HQGram/HQGram
```

Keep the program in a folder you can write to, otherwise it cannot update itself. Data is stored in `~/.local/share/HQGram`. HQGram opens `tg://` links only after you allow it in the settings.

## Checks

```sh
python3 desktop/Telegram/build/test_hqgram_linux.py
python3 desktop/Telegram/SourceFiles/test/test_hq_linux_desktop.py
python3 desktop/Telegram/SourceFiles/test/test_hq_update_linux.py
```
