#!/bin/sh

set -e

echo "---------------------------------------------"
echo "Performing the Initial Config..."
echo "---------------------------------------------"
/usr/local/bin/create-config.sh

echo "---------------------------------------------"
echo "Patching base hrefs..."
echo "---------------------------------------------"
/usr/local/bin/update-base-href.sh

echo "---------------------------------------------"
echo "Config Complete. Nginx Server Started....."
echo "---------------------------------------------"
exec nginx -g "daemon off;"