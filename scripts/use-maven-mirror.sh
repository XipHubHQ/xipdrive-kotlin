#!/bin/sh
# Maven Central refuses GitHub's runners at times, so each later step's Maven takes its packages from this mirror of it.
set -eu
settings="$RUNNER_TEMP/maven-mirror.xml"
cat > "$settings" <<'XML'
<settings>
  <mirrors>
    <mirror>
      <id>central-mirror</id>
      <url>https://maven-central.storage-download.googleapis.com/maven2/</url>
      <mirrorOf>central</mirrorOf>
    </mirror>
  </mirrors>
</settings>
XML
echo "MAVEN_ARGS=${MAVEN_ARGS:-} -gs $settings" >> "$GITHUB_ENV"
