#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

# Sólo el cliente Docker del host necesita acceso al daemon.
export MYSQL_PASSWORD="$(openssl rand -hex 24)"
export MYSQL_ROOT_PASSWORD="$(openssl rand -hex 24)"
[[ -n "$MYSQL_PASSWORD" && -n "$MYSQL_ROOT_PASSWORD" ]]
id=$(docker run --rm -d --tmpfs /var/lib/mysql \
    -p 127.0.0.1::3306 -e MYSQL_DATABASE=floristerialabajo -e MYSQL_USER=ventas_it \
    -e MYSQL_PASSWORD -e MYSQL_ROOT_PASSWORD mysql:8.4 --skip-log-bin)
trap 'docker stop --timeout 15 "$id" >/dev/null' EXIT
unset MYSQL_ROOT_PASSWORD

mysql_it() {
    docker exec -i "$id" sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql --protocol=tcp -h127.0.0.1 -uventas_it floristerialabajo'
}

for intento in {1..60}; do
    if mysql_it <<< 'SELECT 1' >/dev/null 2>&1; then break; fi
    sleep 1
done
mysql_it < sql/schema.sql
puerto=$(docker port "$id" 3306/tcp)
export VENTAS_IT_PORT="${puerto##*:}"
export VENTAS_IT_PASSWORD="$MYSQL_PASSWORD"
unset MYSQL_PASSWORD
mvn -B -ntp -Pmysql-it clean verify
