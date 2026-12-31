#!/bin/bash
# Takes Milo's brain off this Mac. Ollama and its models stay.
NAME=br.casa.milo
FOLDER="$HOME/Milo home"
if [ -d "$HOME/Milo da casa" ]; then FOLDER="$HOME/Milo da casa"; fi
launchctl bootout "gui/$(id -u)/$NAME" 2>/dev/null
rm -f "$HOME/Library/LaunchAgents/$NAME.plist"
# Only the files the installer created. The family's tasks (tarefas.db and its backup) stay, and the folder with them.
if cd "$FOLDER" 2>/dev/null; then
  rm -f milo casa biblioteca.db lugar.json modelo.json conversas.jsonl codigo.json aparelhos.json certificado.pem chave.pem ferramentas-do-celular.json registro.txt
  cd .. && rmdir "$FOLDER" 2>/dev/null || echo "The family's tasks are still in: $FOLDER"
fi
echo "Done."
