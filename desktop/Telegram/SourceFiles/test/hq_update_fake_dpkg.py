"""Package commands in the temporary test installation. No system packages are touched."""

import os
from pathlib import Path
import signal
import sys


root = Path(__file__).parent
name = Path(__file__).name
args = sys.argv[1:]
mode = (root / 'mode').read_text()
installed = root / 'version'
version = '7.5.4-7540400'
assert os.environ['LC_ALL'] == 'C.UTF-8'
assert os.environ['PATH'] == '/usr/sbin:/usr/bin:/sbin:/bin'
assert os.environ['DEBIAN_FRONTEND'] == 'noninteractive'
assert 'PKEXEC_UID' not in os.environ and 'APT_CONFIG' not in os.environ

if name == 'dpkg-query':
    assert args == ['-W', r'-f=${Status}\n${Version}', 'hqgram']
    print('install ok installed')
    print(installed.read_text())
elif name == 'dpkg' and args[0] == '--compare-versions':
    assert args[1:] == [installed.read_text(), 'ge', version]
    sys.exit(int(installed.read_text() < version))
elif name == 'dpkg-deb':
    assert args[0] == '--field'
    if mode == 'swap':
        Path((root / 'source').read_text()).write_bytes(b'replaced')
    if mode == 'signal':
        os.kill(os.getppid(), signal.SIGTERM)
    fields = dict(Package='hqgram', Architecture='amd64', Version=version)
    print('other' if mode == args[2] else fields[args[2]])
else:
    if name == 'apt-get':
        assert args[:-1] == ['install', '-y', '--no-remove', '--no-install-recommends',
                            '-o', 'Dpkg::Lock::Timeout=60', '-o', 'DPkg::Options::=--force-confold']
    else:
        assert name == 'dpkg' and args[:-1] == ['--install']
    copy = Path(args[-1])
    assert copy.parent.parent == root / 'cache'
    assert copy.parent.stat().st_mode & 0o777 == 0o700
    assert copy.stat().st_uid == 0 and copy.read_bytes() == b'signed package'
    (root / 'called').write_text(name)
    if mode == 'busy':
        print('Could not get lock /var/lib/dpkg/lock-frontend', file=sys.stderr)
        sys.exit(100)
    if mode == 'failure':
        sys.exit(1)
    if mode != 'unchanged':
        installed.write_text(version)
