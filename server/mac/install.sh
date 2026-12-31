#!/bin/bash
# Installs Milo's brain on this Mac, for your user only. Does not ask for an administrator password.
# Does everything: installs Ollama if missing, downloads the model, builds the library, starts the program and tests it. Running it again updates.
# With nobody at the keyboard: bash install.sh --city "Halifax, Nova Scotia"  (or --no-questions)
# People go on the site with --person "Leo:child" --person "Alex" (repeating does not duplicate).
# To fix a name already on the site: --rename "Old" "New". Tasks and history follow the person.
# To remove everything: bash uninstall.sh
set -euo pipefail
cd "$(dirname "$0")"
# An installation from before 1.0 stays where it is.
FOLDER="$HOME/Milo home"; PROGRAM=milo
if [ -d "$HOME/Milo da casa" ]; then FOLDER="$HOME/Milo da casa"; PROGRAM=casa; fi
MODEL=""
MINUTES=""
CITY=""
ASK=yes
PEOPLE=()
OLD=""
NEW=""
while [ $# -gt 0 ]; do
  case "$1" in
    --model) MODEL="${2:?the model is missing}"; shift 2;;
    --minutes) MINUTES="${2:?the minutes are missing}"; shift 2;;
    --city) CITY="${2:?the city is missing}"; ASK=no; shift 2;;
    --person) PEOPLE+=("${2:?the name is missing}"); shift 2;;
    --rename) OLD="${2:?the old name is missing}"; NEW="${3:?the new name is missing}"; shift 3;;
    --no-questions) ASK=no; shift;;
    *) echo "Unknown option: $1"; exit 1;;
  esac
done
NAME=br.casa.milo
PLIST="$HOME/Library/LaunchAgents/$NAME.plist"

# On an update, the model already chosen stays.
if [ -z "$MODEL" ] && [ -f "$FOLDER/modelo.json" ]; then MODEL="$(plutil -extract modelo raw -o - "$FOLDER/modelo.json" 2>/dev/null || true)"; fi
MODEL="${MODEL:-gemma4:e4b}"
case "$MODEL" in *[!A-Za-z0-9._:/-]*) echo "Strange model name: $MODEL"; exit 1;; esac
case "$(uname -m)" in arm64) BIN=milo-apple;; x86_64) BIN=milo-intel;; *) echo "This computer is not a known Mac."; exit 1;; esac
[ -f "$BIN" ] || { echo "$BIN is not here. Build it first: bash server/mac/package.sh"; exit 1; }
echo "Mac: $(sysctl -n machdep.cpu.brand_string), $(( $(sysctl -n hw.memsize) / 1073741824 )) GB of memory, macOS $(sw_vers -productVersion)"

answers() { curl -fsS --max-time 5 http://127.0.0.1:11434/api/version >/dev/null 2>&1; }
if ! answers; then
  if [ ! -d /Applications/Ollama.app ] && ! command -v ollama >/dev/null; then
    echo "Installing Ollama, from its official address on GitHub."
    TEMP="$(mktemp -d)"
    curl -fL --progress-bar -o "$TEMP/ollama.zip" https://github.com/ollama/ollama/releases/latest/download/Ollama-darwin.zip
    ditto -xk "$TEMP/ollama.zip" "$TEMP"
    # Only goes in if Apple's signature is whole and approved.
    codesign --verify --deep --strict "$TEMP/Ollama.app" && spctl --assess --type execute "$TEMP/Ollama.app" || { echo "The downloaded Ollama did not pass Apple's check. Nothing was installed."; exit 1; }
    ditto "$TEMP/Ollama.app" /Applications/Ollama.app
    rm -rf "$TEMP"
  fi
  if [ -d /Applications/Ollama.app ]; then open -g -a /Applications/Ollama.app; fi
  echo "Waiting for Ollama to open."
  for i in $(seq 1 60); do answers && break; sleep 2; done
  answers || { echo "Ollama did not open. Open Ollama and run this again."; exit 1; }
fi
OLLAMA="$(command -v ollama || true)"
[ -n "$OLLAMA" ] || OLLAMA=/Applications/Ollama.app/Contents/Resources/ollama
if ! "$OLLAMA" show "$MODEL" >/dev/null 2>&1; then echo "Downloading the model $MODEL. This may take a while."; "$OLLAMA" pull "$MODEL"; fi

mkdir -p "$FOLDER" "$HOME/Library/LaunchAgents"
# The library is built before the running version stops: a failed download changes nothing.
if [ ! -f "$FOLDER/biblioteca.db" ]; then
  echo "Building the library from Simple English Wikipedia."
  "./$BIN" -data "$FOLDER" library
fi
launchctl bootout "gui/$(id -u)/$NAME" 2>/dev/null || true
cp "$BIN" "$FOLDER/$PROGRAM.new"
xattr -d com.apple.quarantine "$FOLDER/$PROGRAM.new" 2>/dev/null || true
chmod 755 "$FOLDER/$PROGRAM.new"
mv -f "$FOLDER/$PROGRAM.new" "$FOLDER/$PROGRAM"

"$FOLDER/$PROGRAM" -data "$FOLDER" model "$MODEL" $MINUTES

cat > "$PLIST" <<END
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$NAME</string>
  <key>ProgramArguments</key><array>
    <string>$FOLDER/$PROGRAM</string><string>-data</string><string>$FOLDER</string><string>serve</string>
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>15</integer>
  <key>StandardOutPath</key><string>$FOLDER/registro.txt</string>
  <key>StandardErrorPath</key><string>$FOLDER/registro.txt</string>
</dict></plist>
END
plutil -lint -s "$PLIST"
# On an update, macOS takes a few seconds to let go of the previous version.
for i in 1 2 3 4 5; do
  launchctl bootstrap "gui/$(id -u)" "$PLIST" 2>/dev/null && break
  [ "$i" -lt 5 ] || { echo "macOS did not let the program open. Restart the Mac and run this again."; exit 1; }
  sleep 3
done

if [ "$ASK" = yes ] && [ ! -f "$FOLDER/lugar.json" ]; then
  echo; echo "For Milo to tell the weather, which city do you live in? Example: Halifax, Nova Scotia"
  read -r -p "City (Enter to skip): " CITY || CITY=""
fi
[ -z "$CITY" ] || "$FOLDER/$PROGRAM" -data "$FOLDER" place "$CITY" || echo "Run this later: \"$FOLDER/$PROGRAM\" place \"City, Province\""

[ -z "${PEOPLE[*]-}" ] || "$FOLDER/$PROGRAM" -data "$FOLDER" people "${PEOPLE[@]}"
[ -z "$OLD" ] || "$FOLDER/$PROGRAM" -data "$FOLDER" rename "$OLD" "$NEW" || echo "The name did not change. The rest of the installation goes on."
echo; echo "Family site:"
SITE=no
for i in $(seq 1 20); do
  if curl -fsS --noproxy milo.local --max-time 3 http://milo.local/ 2>/dev/null | grep -q "<title>Milo</title>"; then SITE=yes; break; fi
  sleep 1
done
if [ "$SITE" = yes ]; then echo "http://milo.local opened on this Mac."
else echo "http://milo.local has not opened yet. The last lines:"; tail -n 5 "$FOLDER/registro.txt" | grep -i site || true; fi

echo; echo "Test on this Mac:"
"$FOLDER/$PROGRAM" -data "$FOLDER" ask "how many legs does a spider have" "what's the weather today" "tell me a dinosaur story"
echo; echo "Mac firewall: $(/usr/libexec/ApplicationFirewall/socketfilterfw --getglobalstate 2>/dev/null || echo unknown)"
echo "If the Mac asks whether '$PROGRAM' may accept connections, choose Allow."
"$FOLDER/$PROGRAM" -data "$FOLDER" pair
echo "For a new code: \"$FOLDER/$PROGRAM\" pair"
