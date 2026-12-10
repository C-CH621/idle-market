#!/usr/bin/env bash
# Called inside trade for maintenance; the internal token never enters host arguments or output.
set -euo pipefail
method=GET
path=/internal/samples
if [[ "${1:-}" == reload ]]; then method=POST; path+=/reload; fi
exec 3<>/dev/tcp/127.0.0.1/18082
printf '%s %s HTTP/1.0\r\nHost: localhost\r\nX-Internal-Token: %s\r\nX-Request-Id: %s\r\nContent-Length: 0\r\n\r\n' "$method" "$path" "$INTERNAL_API_TOKEN" "$2" >&3
cat <&3
