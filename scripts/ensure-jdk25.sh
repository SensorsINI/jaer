#!/usr/bin/env bash
# Find a JDK 25+ and export JAVA_HOME / PATH. Source from other scripts, or run
# to print the chosen JAVA_HOME. Cursor/VS Code tasks often start with the
# desktop Java (Ubuntu 21 here), not the JDK from an interactive shell.
#
# Order: current JAVA_HOME, PATH java, macOS java_home, then common install dirs.

jaer_jdk25_fail() {
    cat >&2 <<'EOF'
No JDK 25+ found for jAER.
jAER compiles to Java 25 bytecode and needs JDK 25+ to compile and to run from git (ant compile / ant run).

Install Eclipse Temurin 25 (LTS) from https://adoptium.net/
  Windows:  https://adoptium.net/temurin/releases/?os=windows&package=jdk&version=25
            or  winget install EclipseAdoptium.Temurin.25.JDK
  macOS:    https://adoptium.net/temurin/releases/?os=mac&package=jdk&version=25
            or  brew install --cask temurin@25
  Linux:    https://adoptium.net/temurin/releases/?os=linux&package=jdk&version=25

Then put that JDK on PATH and set JAVA_HOME to it. Confirm with:  java -version
EOF
    return 1
}

jaer_java_major() {
    local java_bin="$1" ver
    ver="$("$java_bin" -version 2>&1 | awk -F '"' '/version/ { print $2; exit }')" || return 1
    [[ -n "$ver" ]] || return 1
    if [[ "$ver" == 1.* ]]; then
        echo "${ver#1.}" | cut -d. -f1
    else
        echo "${ver%%.*}"
    fi
}

jaer_java_home() {
    local java_bin="$1" home
    home="$("$java_bin" -XshowSettings:properties -version 2>&1 | awk -F ' = ' '/^[[:space:]]*java.home = / { print $2; exit }')"
    if [[ -n "$home" && -x "$home/bin/java" ]]; then
        echo "$home"
        return 0
    fi
    home="$(cd "$(dirname "$java_bin")/.." && pwd)"
    [[ -x "$home/bin/java" ]] || return 1
    echo "$home"
}

jaer_try_jdk25() {
    local java_bin="$1" major home
    [[ -n "$java_bin" && -x "$java_bin" ]] || return 1
    major="$(jaer_java_major "$java_bin")" || return 1
    [[ "$major" =~ ^[0-9]+$ ]] || return 1
    (( major >= 25 )) || return 1
    home="$(jaer_java_home "$java_bin")" || return 1
    export JAVA_HOME="$home"
    export PATH="$JAVA_HOME/bin:$PATH"
    return 0
}

jaer_ensure_jdk25() {
    local current_java="" candidate home
    local -a candidates=()

    if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
        current_java="${JAVA_HOME}/bin/java"
        jaer_try_jdk25 "$current_java" && return 0
    fi
    if command -v java >/dev/null 2>&1; then
        current_java="$(command -v java)"
        jaer_try_jdk25 "$current_java" && return 0
    fi

    if [[ -x /usr/libexec/java_home ]]; then
        home="$(/usr/libexec/java_home -v 25 2>/dev/null || true)"
        if [[ -n "$home" ]]; then
            candidates+=("$home/bin/java")
        fi
    fi

    shopt -s nullglob
    candidates+=(
        "${HOME}/jdk-25"*/bin/java
        "${HOME}/jdk-"*/bin/java
        /usr/lib/jvm/temurin-25*/bin/java
        /usr/lib/jvm/java-25*/bin/java
        /usr/lib/jvm/*25*/bin/java
        /usr/lib/jvm/*/bin/java
        /Library/Java/JavaVirtualMachines/*25*/Contents/Home/bin/java
        /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/java
        "${HOME}/Library/Java/JavaVirtualMachines/"*/Contents/Home/bin/java
        /c/Program\ Files/Eclipse\ Adoptium/jdk-25*/bin/java
        /c/Program\ Files/Java/jdk-25*/bin/java
        /c/Program\ Files/Microsoft/jdk-25*/bin/java
    )
    shopt -u nullglob

    for candidate in "${candidates[@]}"; do
        if jaer_try_jdk25 "$candidate"; then
            echo "Using JDK ${JAVA_HOME} (java on this PATH was older than 25)." >&2
            return 0
        fi
    done

    jaer_jdk25_fail
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
    set -eu
    jaer_ensure_jdk25
    echo "$JAVA_HOME"
fi
