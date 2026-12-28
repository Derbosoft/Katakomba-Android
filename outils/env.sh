# shellcheck shell=bash
# Outils installés sans root sous ~/Android (à sourcer).
export JAVA_HOME="${JAVA_HOME:-$HOME/Android/jdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export ANDROID_NDK_ROOT="${ANDROID_NDK_ROOT:-$ANDROID_HOME/ndk/29.0.14206865}"
export CARGO_HOME="${CARGO_HOME:-$HOME/Android/rust/cargo}"
export RUSTUP_HOME="${RUSTUP_HOME:-$HOME/Android/rust/rustup}"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$CARGO_HOME/bin:$PATH"
