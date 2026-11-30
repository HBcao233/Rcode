# Rcode

A native Android code editor. Kotlin + Jetpack Compose for the UI, Rust for the core logic, connected via [UniFFI](https://mozilla.github.io/uniffi-rs/).

> Status: **M1.0 (minimal editor)**. The app opens `untitled.txt` with an IME-capable canvas editor. File open/save lands later in M1.

## Layout

```
app/        Android app (Kotlin, Compose)
core/       Rust workspace; only crates/rcode-ffi is exposed to Kotlin
scripts/    Build helpers (build-core.sh)
```

## Requirements

- JDK 17 (or a JDK 21 toolchain with `jvmTarget` 17)
- Android SDK (compileSdk 36) and NDK 29
- Rust stable, target `aarch64-linux-android`
- `cargo install cargo-ndk --locked`

## Build

```bash
# Rust core + UniFFI bindings (also run automatically by Gradle :app:buildCore)
bash ./scripts/build-core.sh

# Debug APK
./gradlew :app:assembleDebug

# Checks
(cd core && cargo fmt --all -- --check && cargo clippy --workspace --all-targets -- -D warnings && cargo test --workspace)
./gradlew :app:ktlintCheck :app:testDebugUnitTest
```

## AI-Assisted Development

This project is developed with the assistance of AI/LLM. If you are not comfortable with that, please do not use it.

## Working with Agents (Human Workflow)

Humans collaborating with coding agents on this project follow these steps:

1. **Draft the task sheet.** Ask the agent to draft a task sheet and submit it to a `docs/t233-xxx` branch. The task sheet is a draft for discussion, not yet approved.
2. **Confirm the task sheet.** The human reviews the content, the open questions / options to be decided, and the implementation plan, and makes sure the stated requirements match the intended ones. Once everything is confirmed, submit the task sheet to a `docs/t233-xxx` branch.
3. **Claim the task.** Ask the agent to claim the task from the approved task sheet and create a new branch to start working on it.
4. **Review the result.** The human reviews the code the agent changed and verifies it on a real device.

## Documentation

- [`docs/development.md`](docs/development.md): environment setup and troubleshooting
- [`CONTRIBUTING.md`](CONTRIBUTING.md): workflow and definition of done
- [`CHANGELOG.md`](CHANGELOG.md)
- [`.agents/`](.agents/README.md): goals, roadmap, architecture, ADRs

## License

Dual-licensed under MIT OR Apache-2.0.
