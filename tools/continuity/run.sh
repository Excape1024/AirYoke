#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
classes=${1:-../../app/build/tmp/kotlin-classes/preview}
stdlib=${2:?Provide kotlin-stdlib.jar as argument 2}
rounds=${3:-3}
test -f "$classes/com/airyoke/link/LinkManager.class"
test -f "$stdlib"
mkdir -p build
jvm=$(mktemp -d "$PWD/build/round.XXXXXXXX")
cp="$jvm:$classes:$stdlib"
java -m jdk.compiler/com.sun.tools.javac.Main -cp "$cp" -d "$jvm" jvm/*.java
dotnet build -c Release -warnaserror
app=bin/Release/net8.0/ContinuityLoop.dll
dotnet "$app" single "$cp" "$jvm"
dotnet "$app" v8-bt "$cp" "$jvm"
if [[ -n ${LEGACY_CLASSES:-} ]]; then
    test -f "$LEGACY_CLASSES/com/airyoke/link/LinkManager.class"
    dotnet "$app" legacy "$jvm:$LEGACY_CLASSES:$stdlib" "$jvm"
fi
for ((i=1; i<=rounds; i++)); do
    dotnet "$app" dual-silent "$cp" "$jvm"
    dotnet "$app" dual-reset "$cp" "$jvm"
    dotnet "$app" dual-ack "$cp" "$jvm"
done
