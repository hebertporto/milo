#!/bin/bash
# Installs Milo's brain on this Mac, for your user only. Does not ask for an administrator password.
# Does everything: installs Ollama if missing, downloads the model, builds the library, starts the program and tests it. Running it again updates.
# With nobody at the keyboard: bash install.sh --city "Halifax, Nova Scotia"  (or --no-questions)
# People go on the site with --person "Leo:child" --person "Alex" (repeating does not duplicate).
# To fix a name already on the site: --rename "Old" "New". Tasks and history follow the person.
# To remove everything: bash uninstall.sh
set -euo pipefail
cd "$(dirname "$0")"
FOLDER="$HOME/Milo home"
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
NAME=io.github.hebertporto.milo
PLIST="$HOME/Library/LaunchAgents/$NAME.plist"

# On an update, the model already chosen stays.
if [ -z "$MODEL" ] && [ -f "$FOLDER/model.json" ]; then MODEL="$(sed -n 's/.*"model": *"\([^"]*\)".*/\1/p' "$FOLDER/model.json" | head -n 1)"; fi
MODEL="${MODEL:-gemma4:e4b}"
case "$MODEL" in *[!A-Za-z0-9._:/-]*) echo "Strange model name: $MODEL"; exit 1;; esac
case "$(uname -m)" in arm64) BIN=milo-apple;; x86_64) BIN=milo-intel;; *) echo "This computer is not a known Mac."; exit 1;; esac
[ -f "$BIN" ] || { echo "$BIN is not here. Build it first: bash server/mac/package.sh"; exit 1; }
echo "Mac: $(sysctl -n machdep.cpu.brand_string), $(( $(sysctl -n hw.memsize) / 1073741824 )) GB of memory, macOS $(sw_vers -productVersion)"

APPS=/Applications
if [ ! -d "$APPS/Ollama.app" ] && [ -d "$HOME/Applications/Ollama.app" ]; then APPS="$HOME/Applications"; fi
answers() { curl -fsS --max-time 5 http://127.0.0.1:11434/api/version >/dev/null 2>&1; }
if ! answers; then
  if [ ! -d "$APPS/Ollama.app" ] && ! command -v ollama >/dev/null; then
    echo "Installing Ollama, from its official address on GitHub."
    TEMP="$(mktemp -d)"
    curl -fL --progress-bar -o "$TEMP/ollama.zip" https://github.com/ollama/ollama/releases/latest/download/Ollama-darwin.zip
    ditto -xk "$TEMP/ollama.zip" "$TEMP"
    # Only goes in if Apple's signature is whole and approved.
    codesign --verify --deep --strict "$TEMP/Ollama.app" && spctl --assess --type execute "$TEMP/Ollama.app" || { echo "The downloaded Ollama did not pass Apple's check. Nothing was installed."; exit 1; }
    # An account that is not an administrator cannot write to /Applications: its own Applications folder works the same.
    [ -w /Applications ] || { APPS="$HOME/Applications"; mkdir -p "$APPS"; }
    ditto "$TEMP/Ollama.app" "$APPS/Ollama.app"
    rm -rf "$TEMP"
  fi
  if [ -d "$APPS/Ollama.app" ]; then open -g -a "$APPS/Ollama.app"; fi
  echo "Waiting for Ollama to open."
  for i in $(seq 1 60); do answers && break; sleep 2; done
  answers || { echo "Ollama did not open. Open Ollama and run this again."; exit 1; }
fi
OLLAMA="$(command -v ollama || true)"
[ -n "$OLLAMA" ] || OLLAMA="$APPS/Ollama.app"/Contents/Resources/ollama
if ! "$OLLAMA" show "$MODEL" >/dev/null 2>&1; then echo "Downloading the model $MODEL. This may take a while."; "$OLLAMA" pull "$MODEL"; fi

mkdir -p "$FOLDER" "$HOME/Library/LaunchAgents"
# The library is built before the running version stops: a failed download changes nothing.
if [ ! -f "$FOLDER/library.db" ]; then
  echo "Building the library from Simple English Wikipedia."
  "./$BIN" -data "$FOLDER" library
fi
cp "$BIN" "$FOLDER/milo.new"
xattr -d com.apple.quarantine "$FOLDER/milo.new" 2>/dev/null || true
chmod 755 "$FOLDER/milo.new"
# The running version only stops once the new one is in place and opens.
"$FOLDER/milo.new" -data "$FOLDER" model >/dev/null || { rm -f "$FOLDER/milo.new"; echo "The new version did not open on this Mac. Nothing changed."; exit 1; }
launchctl bootout "gui/$(id -u)/$NAME" 2>/dev/null || true
mv -f "$FOLDER/milo.new" "$FOLDER/milo"

"$FOLDER/milo" -data "$FOLDER" model "$MODEL" $MINUTES

cat > "$PLIST" <<END
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$NAME</string>
  <key>ProgramArguments</key><array>
    <string>$FOLDER/milo</string><string>-data</string><string>$FOLDER</string><string>serve</string>
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>15</integer>
  <key>StandardOutPath</key><string>$FOLDER/log.txt</string>
  <key>StandardErrorPath</key><string>$FOLDER/log.txt</string>
</dict></plist>
END
plutil -lint -s "$PLIST"
# On an update, macOS takes a few seconds to let go of the previous version.
for i in 1 2 3 4 5; do
  launchctl bootstrap "gui/$(id -u)" "$PLIST" 2>/dev/null && break
  [ "$i" -lt 5 ] || { echo "macOS did not let the program open. Restart the Mac and run this again."; exit 1; }
  sleep 3
done

if [ "$ASK" = yes ] && [ ! -f "$FOLDER/place.json" ]; then
  echo; echo "For Milo to tell the weather, which city do you live in? Example: Halifax, Nova Scotia"
  read -r -p "City (Enter to skip): " CITY || CITY=""
fi
[ -z "$CITY" ] || "$FOLDER/milo" -data "$FOLDER" place "$CITY" || echo "Run this later: \"$FOLDER/milo\" place \"City, Province\""

[ -z "${PEOPLE[*]-}" ] || "$FOLDER/milo" -data "$FOLDER" people "${PEOPLE[@]}"
[ -z "$OLD" ] || "$FOLDER/milo" -data "$FOLDER" rename "$OLD" "$NEW" || echo "The name did not change. The rest of the installation goes on."
echo; echo "Family site:"
SITE=no
for i in $(seq 1 20); do
  if curl -fsS --noproxy milo.local --max-time 3 http://milo.local/ 2>/dev/null | grep -q "<title>Milo</title>"; then SITE=yes; break; fi
  sleep 1
done
if [ "$SITE" = yes ]; then echo "http://milo.local opened on this Mac."
else echo "http://milo.local has not opened yet. The last lines:"; tail -n 5 "$FOLDER/log.txt" | grep -i site || true; fi

echo; echo "Test on this Mac:"
"$FOLDER/milo" -data "$FOLDER" ask "how many legs does a spider have" "what's the weather today" "tell me a dinosaur story" \
  || echo "The test question failed. Milo is installed; check that Ollama is open, then try: \"$FOLDER/milo\" ask \"do fish sleep\""
echo; echo "Mac firewall: $(/usr/libexec/ApplicationFirewall/socketfilterfw --getglobalstate 2>/dev/null || echo unknown)"
echo "If the Mac asks whether 'milo' may accept connections, choose Allow."
"$FOLDER/milo" -data "$FOLDER" pair
echo "For a new code: \"$FOLDER/milo\" pair"
