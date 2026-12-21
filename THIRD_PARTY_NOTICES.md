# Third-party notices

## Tactus-authored work

The project grant is GNU GPL version 3 only (`GPL-3.0-only`), as stated in
[COPYRIGHT](COPYRIGHT) and [LICENSE](LICENSE). It does not replace the licenses
or copyright notices of the upstream components below.

## Dictionaries

| Component | Declared license | Where it ships |
| --- | --- | --- |
| AOSP LatinIME Spanish wordlist (`dictionaries/es_wordlist.combined.gz`) | Apache-2.0 | Filtered copy in `rust/tactus-core/data/es_words.txt`, embedded in `libtactus_core.so` |
| AOSP LatinIME English (US) wordlist (`dictionaries/en_US_wordlist.combined.gz`) | Apache-2.0 | Filtered copy in `rust/tactus-core/data/en_words.txt`, embedded in `libtactus_core.so` |

Copyright The Android Open Source Project. Source:
<https://android.googlesource.com/platform/packages/inputmethods/LatinIME/>.
The changes made to the lists are described in
[rust/tactus-core/data/NOTICE](rust/tactus-core/data/NOTICE). The Apache License
2.0 text is in [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt).

## Tokenizer vocabulary

| Component | Declared license | Where it ships |
| --- | --- | --- |
| OpenAI `o200k_base` (from [tiktoken](https://github.com/openai/tiktoken)) | MIT | Repacked, with the same tokens and ranks, in `app/src/main/assets/o200k_base.bin` |

Copyright (c) 2022 OpenAI, Shantanu Jain. The license text is in
[licenses/tiktoken-MIT.txt](licenses/tiktoken-MIT.txt).

## Font

| Component | Declared license | Where it ships |
| --- | --- | --- |
| Inter (Regular, Medium) | SIL Open Font License 1.1 | `app/src/main/res/font/` |

Copyright The Inter Project Authors. The license text is in
[licenses/Inter-OFL.txt](licenses/Inter-OFL.txt).

| Component | Declared license | Where it ships |
| --- | --- | --- |
| [Fluvent Serif](https://github.com/LubrieDev/Fluvent) (Regular, 1.000) | SIL Open Font License 1.1 | `app/src/main/res/font/fluvent_serif.ttf`, only in the text counter |

Copyright 2026 The Fluvent Project Authors. The license text is in
[licenses/Fluvent-OFL.txt](licenses/Fluvent-OFL.txt).

## Rust–Kotlin bridge

| Component | Version | Declared license | Where it ships |
| --- | --- | --- | --- |
| UniFFI (`uniffi`, `uniffi_core`) | 0.33.0 | MPL-2.0 | Linked into `libtactus_core.so`; generates the Kotlin bindings at build time |
| Transitive Rust crates of UniFFI | see `rust/Cargo.lock` | MIT and/or Apache-2.0 | Linked into `libtactus_core.so` where used |
| `regex`, `memmap2`, `unicode-segmentation` and their dependencies | see `rust/Cargo.lock` | MIT and/or Apache-2.0 (`unicode` tables: Unicode-3.0) | Linked into `libtactus_core.so` |
| Rust standard library | stable toolchain | MIT OR Apache-2.0 | Linked into `libtactus_core.so` |
| JNA (`net.java.dev.jna:jna`) | 5.19.1 | Apache-2.0 OR LGPL-2.1-or-later | Java classes and `libjnidispatch.so` in the APK |
| Kotlin standard library | 2.4.21 | Apache-2.0 | Java classes in the APK |

`cargo tree -p tactus-core -e normal --format '{p} {l}'` (run in `rust/`) lists the
exact crates and licenses. MPL-2.0 is a file-level license compatible with
GPL-3.0; UniFFI files stay under MPL-2.0.

## Build tooling

The Gradle Wrapper retains its Apache-2.0 text in `gradle/wrapper/LICENSE`.
Android SDK, NDK, Gradle, AGP, Rust/Cargo and cargo-ndk are build tools with
their own terms and are not relicensed by the Tactus grant.
