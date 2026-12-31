#!/bin/bash
# linux.sh <folder with the .deb> <image>: installs the package in a clean system, starts it without a network,
# closes and removes it. The archive holds the same program.
set -euo pipefail
folder=$(cd "$1" && pwd) image=$2 name=hqgram-check
[ "$(ls "$folder"/*.deb | wc -l)" = 1 ]
cat > /tmp/inside.sh <<'I'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
apt-get -qq update
apt-get -qq install -y --no-install-recommends /files/*.deb > /tmp/apt.log 2>&1 || { tail -20 /tmp/apt.log; exit 1; }
if ldd /usr/lib/hqgram/HQGram | grep 'not found'; then exit 1; fi
apt-get -qq install -y --no-install-recommends xvfb xauth x11-utils dbus dbus-x11 procps > /tmp/apt.log 2>&1 || { tail -20 /tmp/apt.log; exit 1; }
echo "installed $(dpkg-query -W -f '${Version}' hqgram)"
useradd -m tester
touch /tmp/ready
while [ ! -f /tmp/go ]; do sleep 0.3; done
su tester -c 'cd ~ && mkdir -m700 -p /tmp/rt && XDG_RUNTIME_DIR=/tmp/rt QT_QPA_PLATFORM=xcb dbus-run-session -- xvfb-run -a -s "-screen 0 1280x1024x24" bash /tmp/start.sh'
apt-get -qq remove -y hqgram > /dev/null 2>&1
test ! -e /usr/bin/hqgram -a ! -e /usr/lib/hqgram
echo 'removed, all good'
I
cat > /tmp/start.sh <<'I'
hqgram > ~/out.log 2>&1 &
program=$!
window=
for i in $(seq 60); do
  sleep 0.5
  kill -0 $program 2> /dev/null || { echo 'the program has closed'; tail -20 ~/out.log ~/.local/share/HQGram/log.txt; exit 1; }
  window=$(xwininfo -root -tree | grep -i '"com.hqgram.desktop"' | head -1)
  [ -n "$window" ] && break
done
[ -n "$window" ] || { echo 'no window'; exit 1; }
sleep 10
kill -0 $program 2> /dev/null || { echo 'the program has closed after its start'; exit 1; }
echo "started, window: $window"
hqgram -quit
for i in $(seq 40); do kill -0 $program 2> /dev/null || { echo closed; exit 0; }; sleep 0.3; done
echo 'does not close'
exit 1
I
docker run -d --name $name -v "$folder:/files:ro" -v /tmp/inside.sh:/tmp/inside.sh:ro -v /tmp/start.sh:/tmp/start.sh:ro "$image" bash /tmp/inside.sh > /dev/null
trap 'docker rm -f $name > /dev/null' EXIT
for i in $(seq 600); do
  docker exec $name test -f /tmp/ready 2> /dev/null && break
  [ "$(docker inspect -f '{{.State.Running}}' $name)" = true ] || break
  sleep 1
done
docker network disconnect bridge $name
docker exec $name touch /tmp/go || true
code=$(timeout 300 docker wait $name || echo 1)
docker logs $name
exit "$code"
