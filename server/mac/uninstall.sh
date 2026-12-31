#!/bin/bash
# Takes Milo's brain off this Mac. Ollama and its models stay.
NAME=io.github.hebertporto.milo
FOLDER="$HOME/Milo home"
launchctl bootout "gui/$(id -u)/$NAME" 2>/dev/null
rm -f "$HOME/Library/LaunchAgents/$NAME.plist"
# Only the files the installer created. The family's tasks (tasks.db and its backup) stay, and the folder with them.
if cd "$FOLDER" 2>/dev/null; then
  rm -f milo library.db place.json model.json conversations.jsonl code.json devices.json certificate.pem key.pem phone-tools.json log.txt
  cd .. && rmdir "$FOLDER" 2>/dev/null || echo "The family's tasks are still in: $FOLDER"
fi
echo "Done."
