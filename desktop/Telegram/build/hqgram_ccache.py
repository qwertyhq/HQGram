"""Compiler cache of the GitHub builds: compiled files are kept between runs in a public place."""

import os
from pathlib import Path
import shutil
import subprocess
import sys
import time


def environment(folder):
    return {
        'CCACHE_DIR': str(folder), 'CCACHE_NOCOMPRESS': '1', 'CCACHE_MAXSIZE': '15G',
        'CCACHE_SLOPPINESS': 'pch_defines,time_macros,include_file_mtime,include_file_ctime',
    }


def clean(folder, secret):
    """Anyone may read the cache of a public repository, so nothing with the api_hash stays there."""
    # A compiler may keep a text in pieces of eight bytes.
    pieces = [secret[i:i + 8].encode('ascii') for i in range(0, len(secret) - 7, 8)]
    pieces += [secret[i:i + 4].encode('utf-16-le') for i in range(0, len(secret) - 3, 4)]
    removed = 0
    for path in sorted(folder.rglob('*')):
        if path.is_file() and not path.is_symlink():
            data = path.read_bytes()
            if any(piece in data for piece in pieces):
                path.unlink()
                removed += 1
    return removed


def forget(folder, before):
    """ccache touches each file it uses. The old ccache of the Telegram image cannot evict by age."""
    removed = 0
    for path in sorted(folder.rglob('*')):
        if (path.is_file() and path.name not in ('ccache.conf', 'stats', 'CACHEDIR.TAG')
                and path.stat().st_mtime < before):
            path.unlink()
            removed += 1
    return removed


def finish(folder, secret, started, expected=True):
    """Keep only what this build has used, without the api_hash."""
    print('Cached files of older builds removed:', forget(folder, started - 60), flush=True)
    subprocess.run(['ccache', '--cleanup'], check=True, stdout=subprocess.DEVNULL)
    subprocess.run(['ccache', '--show-stats'], check=True)
    removed = clean(folder, secret)
    print('Cached files with the api_hash removed:', removed, flush=True)
    if not removed and expected:
        # config_api.cpp is compiled every time, so the search itself must be broken.
        shutil.rmtree(folder, ignore_errors=True)
        raise ValueError('The compiler cache could not be checked for the api_hash.')


def main():
    """hqgram_ccache.py [--android] FOLDER COMMAND…: run a build with the cache."""
    android = sys.argv[1] == '--android'  # Its api_hash is in Java, the compiler never sees it.
    if android:
        del sys.argv[1]
    secret = os.environ.pop('TELEGRAM_API_HASH') if android else os.environ['TELEGRAM_API_HASH']
    folder = Path(sys.argv[1]).resolve()
    folder.mkdir(parents=True, exist_ok=True)
    os.environ.update(environment(folder))
    subprocess.run(['ccache', '--zero-stats'], check=True, stdout=subprocess.DEVNULL)
    started = time.time()
    subprocess.run(sys.argv[2:], check=True)
    finish(folder, secret, started, expected=not android)


if __name__ == '__main__':
    main()
