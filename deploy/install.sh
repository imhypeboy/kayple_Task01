#!/usr/bin/env bash
set -euo pipefail

cd -- "${1:?Usage: sudo bash deploy/install.sh /path/to/staging-directory}"
test -s booking.jar
test -s dist/index.html

if [[ ! -f /etc/kayple-booking.env ]]; then
    umask 077
    test -s sms-api-key
    sms_key=$(<sms-api-key)
    db_password=$(awk '/DB app .*비밀번호 / { print $NF; exit }' /home/ubuntu/README-server.txt)
    test -n "$db_password"
    [[ $sms_key =~ ^[a-zA-Z0-9_]+$ ]]
    [[ $db_password =~ ^[a-zA-Z0-9]+$ ]]
    admin_password=$(openssl rand -hex 16)
    printf 'DB_PASSWORD=%s\nADMIN_USER=admin\nADMIN_PASSWORD=%s\nSMS_API_KEY=%s\nCOOKIE_SECURE=true\n' \
        "$db_password" "$admin_password" "$sms_key" > /etc/kayple-booking.env
fi

install -d -m 755 /opt/kayple-booking /var/www/kayple-booking /var/www/kayple-booking/assets
install -m 644 booking.jar /opt/kayple-booking/booking.jar.new
mv -f /opt/kayple-booking/booking.jar.new /opt/kayple-booking/booking.jar
install -m 644 dist/assets/* /var/www/kayple-booking/assets/
install -m 644 dist/index.html /var/www/kayple-booking/index.html.new
mv -f /var/www/kayple-booking/index.html.new /var/www/kayple-booking/index.html
install -m 644 deploy/kayple-booking.service /etc/systemd/system/kayple-booking.service
install -m 644 deploy/kayple-booking.nginx /etc/nginx/sites-available/kayple-booking
ln -sfn /etc/nginx/sites-available/kayple-booking /etc/nginx/sites-enabled/kayple-booking
nginx -t
systemctl daemon-reload
systemctl enable kayple-booking.service
systemctl restart kayple-booking.service

ready=0
for attempt in {1..40}; do
    if curl -fsS http://127.0.0.1:8080/api/slots >/dev/null 2>&1; then
        ready=1
        break
    fi
    sleep 1
done
if (( ! ready )); then
    journalctl -u kayple-booking -n 45 --no-pager
    exit 1
fi
systemctl reload nginx
