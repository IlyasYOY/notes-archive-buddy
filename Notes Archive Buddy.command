#!/bin/zsh
set -eu
cd "${0:A:h}"
export PATH="/opt/homebrew/bin:/usr/local/bin:$HOME/.local/bin:$PATH"
if [[ ! -x .venv/bin/python ]]; then
  print 'Для первой установки выполни make setup-prepare в папке Notes Archive Buddy.'
  exit 1
fi
exec make capture
