"""Remove build-machine paths from linked binaries before signing."""

import mmap
import os
from pathlib import Path
import sys


def scrub(binary, roots):
    with binary.open('r+b') as stream, mmap.mmap(stream.fileno(), 0) as data:
        for root in sorted(roots, key=len, reverse=True):
            for encoding in ('utf-8', 'utf-16le'):
                needle = root.encode(encoding)
                fill = '_'.encode(encoding)
                replacement = fill * (len(needle) // len(fill))
                offset = data.find(needle)
                while offset >= 0:
                    data[offset:offset + len(needle)] = replacement
                    offset = data.find(needle, offset + len(needle))


if __name__ == '__main__' and sys.argv[1] == 'Release':
    roots = set()
    for path in (Path(__file__).resolve().parents[3], Path.home()):
        if path != path.parent:
            roots.update((str(path) + os.sep, path.as_posix() + '/'))
    scrub(Path(sys.argv[2]), roots)
