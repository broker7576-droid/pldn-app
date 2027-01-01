#!/bin/bash
# Serverda: bash story-install.sh   (stories.js shu papkada yoki /root/pldn-server da bo'lsin)
set -e
D=/root/pldn-server
C=/etc/caddy/Caddyfile
[ -f stories.js ] && [ "$(pwd)" != "$D" ] && cp stories.js $D/
cd $D
node --check stories.js
pm2 delete stories >/dev/null 2>&1 || true
if ss -ltn | grep -q ':3047 '; then echo "XATO: 3047-port band"; exit 1; fi
pm2 start stories.js --name stories
pm2 save
sleep 3
curl -fsS http://127.0.0.1:3047/story/health; echo
if ! grep -q '127.0.0.1:3047' $C; then
  B=$C.bak.$(date +%s); cp $C $B
  sed -i '0,/134-255-228-146\.sslip\.io.*{/s//&\n\thandle \/story\/* {\n\t\treverse_proxy 127.0.0.1:3047\n\t}/' $C
  if ! grep -q '127.0.0.1:3047' $C || ! caddy validate --config $C --adapter caddyfile >/dev/null 2>&1; then
    cp $B $C; echo "XATO: Caddyfile o'zgartirilmadi. 'cat $C' natijasini yuboring."; exit 1
  fi
  systemctl reload caddy
fi
sleep 2
curl -fsS https://134-255-228-146.sslip.io/story/health && echo " <- TAYYOR"
df -h $D
