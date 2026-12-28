# Tactus

A keyboard for Android. The interface is written in **Kotlin** and the text logic in **Rust**; the two are connected with [UniFFI](https://github.com/mozilla/uniffi-rs).

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/cover-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/cover-light.png" alt="Tactus on a phone, holding the o to type ó" width="100%"></picture>
<br><br><br><br><br><br><br><br>

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/themes-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/themes-light.png" alt="The same screen in light and dark" width="100%"></picture>
<br><br><br><br><br><br><br><br>

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/accents-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/accents-light.png" alt="The long-press options of the o, with ó under the finger" width="100%"></picture>
<br><br><br><br><br><br><br><br>

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/typing-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/typing-light.png" alt="Autocorrection and the symbols page" width="100%"></picture>
<br><br><br><br><br><br><br><br>

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/clipboard-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/clipboard-light.png" alt="The clipboard panel" width="100%"></picture>
<br><br><br><br><br><br><br><br>

<picture><source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/yours-dark.png"><img src="https://raw.githubusercontent.com/LubrieDev/Tactus/main/docs/images/yours-light.png" alt="The settings of Tactus" width="100%"></picture>

The pictures are real captures from an emulator. [scripts/showcase/](scripts/showcase/) takes them again: `capture.py`, then `render.py`, which needs a checkout of [Design](https://github.com/LubrieDev/Design) next to this one.

```
┌───────────────────── app (Kotlin) ─────────────────────┐
│  KeyboardView ──tap────▶ TactusIme ──Key──▶ ┌────────┐ │
│  SuggestionStrip ◀──suggestions──────────── │ Rust   │ │
│  InputConnection ◀──EditAction───────────── │ engine │ │
└──────────────────────────────────────────── └────────┘ ┘
```

The view only draws and detects taps. The Rust engine decides what text is typed (capitals, composing word, suggestions) and returns actions (`Compose`, `Commit`, `DeleteBackward`, `Enter`), which Kotlin applies to the text field.

## Structure

```
app/                         Android app
  build.gradle.kts           Includes the cargoBuild and uniffiBindgen tasks
  src/main/java/dev/tactus/keyboard/
    TactusIme.kt             The keyboard service (InputMethodService)
    KeyboardView.kt          Draws the keys and handles touches
    SuggestionStrip.kt       Suggestion strip and toolbar
    CounterRow.kt            The text counter that takes the toolbar's place
    TextCounter.kt           Reads the field and counts off the main thread
    Layouts.kt               Layouts: letters (QWERTY) and symbols
    MainActivity.kt          The app: enable the keyboard, try it and its settings
    Settings.kt              User settings (SharedPreferences "tactus")
    OrdoControls.kt          Ordo switch and segmented control
    ClipboardPanel.kt        Clipboard panel
    EmojiPanel.kt            Emoji panel (optional): recents and eight categories
    EmojiData.kt             The emoji of each category
    Backup.kt                Saves and restores settings and what was learned as JSON
    GlyphFonts.kt            The key typeface: built-in, or a .ttf/.otf the user adds
    SwapIconDrawable.kt      Icon that turns into another one
    Updater.kt               Checks GitHub Releases, downloads and installs updates
    UpdateDialog.kt          The “Update now” dialog
  src/main/res/values/       English texts (default language); values-es/ in Spanish
  src/main/res/xml/method.xml  Keyboard declaration for the system
rust/
  tactus-core/               Keyboard engine (library shipped in the APK)
    src/engine.rs            State machine: keys → actions
    src/dictionary.rs        Dictionary, suggestions and autocorrection
    src/touch.rs             Learns where the user presses each key
    src/stats.rs             Text counter: tokens, words and characters
    data/es_words.txt        118,549 words with frequency (from AOSP, Apache 2.0; see data/NOTICE)
    uniffi.toml              Generated Kotlin package: dev.tactus.core
  tactus-tokens/             o200k_base tokenizer over a memory-mapped vocabulary
    examples/pack.rs         Writes app/src/main/assets/o200k_base.bin
    tests/reference.rs       Compares the counts with tiktoken-rs
  uniffi-bindgen/            Tool that generates the Kotlin bindings
```

## Requirements

- Android SDK (compileSdk 36) and NDK `28.2.13676358`. The app runs on Android 9 (API 28) and later
- JDK 17 or later
- Rust with the Android targets and [cargo-ndk](https://github.com/bbqsrc/cargo-ndk):
  ```sh
  rustup target add aarch64-linux-android x86_64-linux-android
  cargo install cargo-ndk
  ```

## Build and install

```sh
./gradlew installDebug        # builds Rust + Kotlin and installs on the device
```

Before the build, Gradle runs `cargoBuild` (builds `tactus-core` with cargo-ndk into `app/build/rustJniLibs/`) and `uniffiBindgen` (generates `dev.tactus.core` into `app/build/generated/uniffi/kotlin/`). The bindings are not versioned: they appear after the first build.

If `java` is not on the PATH, point to the JDK with `JAVA_HOME=/path/to/jdk ./gradlew ...`.

By default it builds for `arm64-v8a` (phones) and `x86_64` (emulator). Change it in `gradle.properties` (`tactus.abis`).

## Enable the keyboard

Open the Tactus app and follow the two steps, or use adb:

```sh
adb shell ime enable dev.tactus.keyboard/.TactusIme
adb shell ime set dev.tactus.keyboard/.TactusIme
```

> **Emulator:** if the keyboard does not appear when you tap a field, the emulator has a hardware keyboard enabled. Turn on *Settings → System → Keyboard → On-screen keyboard → Show virtual keyboard*, or run `adb shell settings put secure show_ime_with_hard_keyboard 1`.

## Engine tests

```sh
cd rust && cargo test
```

## Adding functions to the engine

1. Write the function in `rust/tactus-core` and mark it with `#[uniffi::export]` (or as a method inside the exported `impl KeyboardEngine`). New types derive `uniffi::Record`, `uniffi::Enum` or `uniffi::Object`.
2. Build: it shows up in Kotlin in camelCase inside `dev.tactus.core`.

## What this first version includes

- QWERTY layout, with ñ in Spanish and without it in English, a numbers and symbols layer and a second layer
  (`=\<`) with ~ | • √ π ÷ × £ € ¥ ° { } © ™ ✓ and others, and `<` `>` on both sides of the space bar
- Shift (one letter), Caps Lock (second tap) and automatic capital at the start of a sentence
- Suggestions and autocorrection in Spanish or English, chosen in the app or with a quick
  swipe over the space bar, which shows the current one
- Composing word and suggestions that ignore accents ("como" → "cómo")
- Autocorrection on space or punctuation, combining each word's frequency with where each
  tap landed: "pequelo" → "pequeño" because the l is next to the ñ. It also restores
  accents ("tambien" → "también") and the ñ typed as n ("pequeno" → "pequeño", "ano" → "año"),
  adds English apostrophes ("dont" → "don't", "im" → "I'm") and fixes extra or swapped letters. The correction is
  shown first in the strip (highlighted, with what was typed “in quotes” to its left);
  Backspace right after undoes it, and then that word is not corrected again
- Backspace repeats when held; fast two-finger typing
- Enter runs the field's action (Send, Search…) or inserts a line break
- No suggestions in passwords, emails and URLs; numeric fields open on the symbols layer
- Light and dark theme following the system
- Adaptive touch areas: the keyboard learns which way your taps drift on each key and
  shifts its touch area (the drawing does not change). A tap counts as a hit if it is not
  deleted right away; if it is deleted and a neighbouring key is pressed, that shows which
  one was meant. Only per-key averages are stored, never the text, and they can be reset
  from the app. The edge keys (q, a, p, ñ) start already shifted slightly inwards and share
  what they learn
- Holding a key offers variants: ñ on the n, accents on the vowels, ç, ¿, ¡, €…
  The key's corner shows the first one, which is preselected; slide to change it
- 46 dp rows, like Google's keyboard (42 or 52 from the settings)
- Holding the space bar and dragging moves the cursor one character every 6 dp, without
  typing the space
- Two spaces in a row after a word type “. ”
- Toolbar when no word is being typed: settings, clipboard, undo, redo, select all, move
  the cursor (repeats when held), copy and cut (with text selected) and clear all text
  (Undo brings it back). Clipboard and Select all turn into an × that closes the panel or
  clears the selection
- Text counter behind the arrow on the toolbar: tokens (OpenAI's `o200k_base`), words
  (Unicode UAX #29) and characters (as the reader sees them) of the field, or of the
  selection. It works offline, reads the text only while it is on screen, never reads
  passwords and stores nothing. A `≥` means the app handed over only part of the text;
  some apps do that without saying, and then the numbers are lower than the real ones.
  Token counts are of the plain text: they do not include an API's message format, nor
  match other models' tokenizers. It can be turned off in the app
- Optional emoji key (off by default, in the app's settings): it sits next to the comma
  and opens a panel in place of the keys, with the recent ones and eight categories, "ABC"
  to go back and a Delete key that repeats when held. Emoji the phone's font cannot draw are
  left out, and the recents can be cleared with one button
- Backup: the app saves the settings, the words you keep, where you press and the key
  typeface to a JSON file, and restores them from one. Restoring accepts only known keys with
  valid values, so an edited or foreign file cannot set anything else. The clipboard is never
  included, since it only lives in memory on purpose
- Clipboard with the last 30 copied items, in a two-column grid, in memory only; it does
  not keep what the app marks as private (passwords, codes). A long press marks a card with
  “Remove” and one more tap removes it; if it is what is on the system clipboard right now,
  it is cleared from there too, so it does not come back until it is copied again
- Designed with the Ordo system: Fluvent Sans (Fluvent Serif for headings and the counter), a single terracotta accent, 1 px lines; icons with
  the Axioma stroke. The navigation bar takes the keyboard's colour
- App with a two-step setup (it disappears once Tactus is the active keyboard), a test
  field and settings: suggestions, autocorrection, automatic capitals, double-space period,
  key height, long-press time, highlighted L, vibration, sound, update checks, and clearing
  what was learned (words that are not corrected and where you press)
- Updates from the app: when it opens it checks the latest GitHub release (at most once a
  day; it can be turned off). If there is a new version, a notice appears with “Update now”,
  which downloads the APK with its progress and only installs it if its size and SHA-256 are
  the ones GitHub publishes, it is Tactus, it is newer and it is signed with the same key;
  Android asks for confirmation. That is why the app has the Internet permission, but only
  the app uses it: the keyboard never connects. A debug build only offers to open the
  release page
- App in English and Spanish, following the system language or the one chosen in the app
  (from Android 13 it is the same as Settings → Apps → Language). The keyboard's labels
  follow it; the typing language is chosen apart

## Publishing a release

The signed APK is published on [GitHub Releases](https://github.com/LubrieDev/Tactus/releases)
by the [.github/workflows/release.yml](.github/workflows/release.yml) workflow:

1. Bump `versionName` (and `versionCode`) in `app/build.gradle.kts`.
2. Create and push the tag: `git tag v0.1.0 && git push origin v0.1.0`.

The workflow checks that the tag matches `versionName`, runs the engine tests, builds for
`arm64-v8a`, `armeabi-v7a` and `x86_64`, signs the APK and creates the release with it and
its SHA-256. It needs these repository secrets (*Settings → Secrets and variables →
Actions*):

| Secret | Content |
| --- | --- |
| `TACTUS_KEYSTORE_BASE64` | The keystore in base64: `base64 -w0 tactus-release.jks` |
| `TACTUS_KEYSTORE_PASSWORD` | Keystore password |
| `TACTUS_KEY_ALIAS` | Key alias |
| `TACTUS_KEY_PASSWORD` | Key password |

The APK must be named `Tactus-v<version>.apk` (the workflow already does this): it is the
one the app's updater looks for, together with the SHA-256 sum GitHub computes when it is
uploaded. The signing key must always be the same, or installed copies cannot update.

To test the updater without publishing anything, a debug build reads another source from
`files/update_source.txt` (three lines: the API, page and downloads URLs); on the emulator
it can be a local HTTP server at `http://10.0.2.2:<port>/`.

To sign locally, put the same four properties (`tactus.signing.storeFile`,
`tactus.signing.storePassword`, `tactus.signing.keyAlias`, `tactus.signing.keyPassword`)
in `~/.gradle/gradle.properties`, never in the repository, and run
`./gradlew assembleRelease -Ptactus.abis=arm64-v8a,armeabi-v7a,x86_64`. Without them, the
release APK is unsigned.

## License

Tactus is free software under the GNU General Public License **version 3 only**
(SPDX `GPL-3.0-only`). See [LICENSE](LICENSE) and [COPYRIGHT](COPYRIGHT). Third-party
components (the AOSP dictionary, the Fluvent fonts, UniFFI, JNA…) keep their own licenses;
see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
