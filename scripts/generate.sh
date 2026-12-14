#!/bin/sh
# Makes the SDK from openapi.json, the API's document: scripts/sdk-document.jq writes the document
# it is generated from, openapi-generator 7.17.0 generates the client from that with
# openapi-generator.yaml, this script changes what it writes as each step below says, and writes
# ApiVersion.kt from the document's info.version and server and the version the settings give the
# SDK. Nothing it writes is edited by hand. XipDrive.kt is the SDK's own, which it leaves as it is.
# The generator is openapi-generator-cli on the PATH or, where OPENAPI_GENERATOR_JAR names one, that
# jar run by java. Nothing is fetched.
set -eu
cd "$(dirname "$0")/.."

sources=src/main/kotlin/com/xiphub/xipdrive/sdk/kotlin

generator() {
  if [ -n "${OPENAPI_GENERATOR_JAR:-}" ]; then
    java -jar "$OPENAPI_GENERATOR_JAR" "$@"
  else
    openapi-generator-cli "$@"
  fi
}
have=$(generator version)
if [ "$have" != 7.17.0 ]; then
  echo "openapi-generator is $have, and this SDK is generated with 7.17.0." >&2
  exit 1
fi

if ! version=$(jq -er '.info.version | select(test("^[0-9]{4}-[0-9]{2}-[0-9]{2}$"))' openapi.json); then
  echo "openapi.json's info.version is not a day, as 2026-09-26 is." >&2
  exit 1
fi
if ! origin=$(jq -er '.servers
  | select(length == 1 and (.[0] | keys) == ["url"])
  | .[0].url | select(test("^https://[a-z0-9.-]+$"))' openapi.json); then
  echo "openapi.json's servers aren't one https address." >&2
  exit 1
fi
sdk=$(sed -n 's/^artifactVersion: \([0-9][0-9.]*\)$/\1/p' openapi-generator.yaml)
if [ -z "$sdk" ]; then
  echo "openapi-generator.yaml's artifactVersion gives the SDK no version." >&2
  exit 1
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
jq -f scripts/sdk-document.jq openapi.json > "$work/openapi.json"

# The Kotlin files the last run wrote go first, so that one the document no longer makes doesn't stay.
if [ -f .openapi-generator/FILES ]; then
  grep -E '^src/main/kotlin/([A-Za-z0-9_]+/)*[A-Za-z0-9_]+\.kt$' .openapi-generator/FILES |
    while IFS= read -r file; do
      rm -f "./$file"
    done
fi

generator generate -g kotlin -i "$work/openapi.json" -o . -c openapi-generator.yaml

# Rewrites a generated file with an awk program, given last, which stops the run where the generator
# wrote the file another way than the program knows.
rewrite() {
  file=$1
  shift
  if ! awk "$@" "$file" > "$work/rewritten"; then
    echo "openapi-generator wrote $file another way: see what scripts/generate.sh should do with it." >&2
    exit 1
  fi
  cat "$work/rewritten" > "$file"
}

# A member a request leaves unset isn't sent. As generated, it goes as null, which the API refuses.
rewrite "$sources/infrastructure/Serializer.kt" '
  /^    val kotlinxSerializationJson: Json by lazy [{]$/ {
    print "    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)"
    declared++
  }
  { print }
  /^            encodeDefaults = true$/ { print "            explicitNulls = false"; unsent++ }
  END { exit !(declared == 1 && unsent == 1) }
'

# The client's fields for keys and passwords, one each for the whole process, go: nothing reads them.
# A decoder's error quotes what it could not read, an address or a time that could not be read among
# them, so the error thrown in its place quotes nothing. And a successful answer that holds nothing,
# empty or null, came back as a success with no data, and one of a type the client doesn't read, such
# as a page of HTML, as another error: each is the same error. The audit trail's JSON lines are
# answered as they came, an empty range as an empty string, where the generator would read them as
# one JSON value. A refused call's error keeps the body only where it reads as the API's refusal.
# The generator's notes to itself go too.
rewrite "$sources/infrastructure/ApiClient.kt" '
  /^        val apiKey(Prefix)?: MutableMap<String, String> = mutableMapOf\(\)$/ { cut++; next }
  /^        var (username|password|accessToken): String\? = null$/ { cut++; next }
  /^ *\/\/ TODO/ { notes++; next }
  /^            mediaType == null \|\| \(mediaType\.startsWith\("application\/"\) && mediaType\.endsWith\("json"\)\) -> [{]$/ {
    print "            mediaType == \"application/x-ndjson\" -> body.string() as? T"
    lines++
  }
  /^                Serializer\.kotlinxSerializationJson\.decodeFromString<T>\(bodyContent\)$/ {
    print "                try {"
    print "                    Serializer.kotlinxSerializationJson.decodeFromString<T>(bodyContent)"
    print "                } catch (unread: Exception) {"
    print "                    throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(response.code)"
    print "                }"
    wrapped++
    next
  }
  /^                    responseBody\(it, accept\),$/ {
    print "                    responseBody<T>(it, accept)"
    print "                        ?: throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(it.code),"
    held++
    next
  }
  /^            else ->  throw UnsupportedOperationException\("responseBody currently only supports / {
    print "            else -> throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(response.code)"
    other++
    next
  }
  /^                    it\.body\?\.string\(\),$/ {
    print "                    it.body?.string()?.takeIf { body -> com.xiphub.xipdrive.sdk.kotlin.readRefusal(body) != null },"
    refused++
    next
  }
  { print }
  END { exit !(cut == 5 && notes == 3 && lines == 1 && wrapped == 1 && held == 1 && other == 1 && refused == 2) }
'

# A download's 302 is its answer: the signed address in Location. An answer that is anything else,
# or whose address can't be read, is the error that quotes nothing, since the address is its own
# credential. The call's @return is the document's own words for the address.
address=$(jq -er '.paths["/files/{file_id}/content"].get.responses["302"].headers.Location.description' openapi.json)
rewrite "$sources/api/XipDriveApi.kt" -v address="$address" '
  $0 == "     * @return java.net.URI" { print "     * @return " address; described++; next }
  /^    suspend fun getFileContent\(/ { download = 1 }
  download && /^            ResponseType\.Success -> \(localVarResponse as Success<\*>\)\.data as java\.net\.URI$/ {
    print "            ResponseType.Success -> throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(localVarResponse.statusCode)"
    succeeded++
    next
  }
  download && /^            ResponseType\.Redirection -> throw / {
    print "            ResponseType.Redirection -> localVarResponse.headers[\"location\"]?.singleOrNull()"
    print "                ?.takeIf { localVarResponse.statusCode == 302 }"
    print "                ?.let { runCatching { java.net.URI.create(it) }.getOrNull() }"
    print "                ?: throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(localVarResponse.statusCode)"
    redirected++
    download = 0
    next
  }
  { print }
  END { exit !(described == 1 && succeeded == 1 && redirected == 1) }
'

# An error status's message holds its status alone, never its body, which an app's log would keep:
# XipDrive.refusal reads the API's refusal from the exception's response. A 1xx, or a 3xx that is no
# download, can't be read, and its error keeps the status.
rewrite "$sources/api/XipDriveApi.kt" '
  /throw ServerException[(]"Server error : / { held += sub(/ [$][{]localVarError[.]body[}]"/, "\""); server++ }
  /^            ResponseType[.](Informational|Redirection) -> throw UnsupportedOperationException[(]/ {
    sub(/throw UnsupportedOperationException[(].*$/, "throw com.xiphub.xipdrive.sdk.kotlin.UnreadableAnswer(localVarResponse.statusCode)")
    unread++
  }
  { print }
  END { exit !(server > 0 && held == server && unread == 2 * server - 1) }
'

# A data class prints every member it holds. A part's upload address is its own credential: in the
# two that hold one, it prints as *.
for model in UploadPartsInner UploadPartUrlsPartsInner; do
  rewrite "$sources/model/$model.kt" -v model="$model" '
    $0 == "data class " model " (" { constructor = 1 }
    constructor && /^    val [^:]+:/ || constructor && /^    @Contextual .* val [^:]+:/ {
      name = $2
      sub(/:$/, "", name)
      label = name
      gsub(/`/, "", label)
      if (label == "url") held++
      printed = printed (printed == "" ? "" : ", ") label "=" (label == "url" ? "*" : "${" name "}")
    }
    # The constructor ends the class, or opens its body where the class has one.
    constructor && /^[)]( [{])?$/ {
      constructor = 0
      print ") {"
      print "    // The address is its own credential: it prints as *."
      print "    override fun toString(): kotlin.String ="
      print "        \"" model "(" printed ")\""
      print ($0 == ")" ? "}" : "")
      written++
      next
    }
    { print }
    END { exit !(held == 1 && written == 1) }
  '
done

# The generator writes a comment's characters as HTML entities, which a reader of the sources would
# see as they are: each comment's are written back.
grep -E '^src/main/kotlin/.*\.kt$' .openapi-generator/FILES > "$work/kotlin"
while IFS= read -r file; do
  awk '
    /^[ \t]*\/[*]/ { inside = 1 }
    inside {
      if ($0 ~ /[*]\//) {
        inside = 0
      }
      gsub(/\\&quot;/, "\"")
      gsub(/&quot;/, "\"")
      gsub(/&#39;/, "\047")
      gsub(/&#x60;/, "`")
      gsub(/&#x3D;/, "=")
      gsub(/&lt;/, "<")
      gsub(/&gt;/, ">")
      gsub(/&amp;/, "\\&")
    }
    { print }
  ' "$file" > "$work/comments.kt"
  cat "$work/comments.kt" > "$file"
done < "$work/kotlin"

if grep -rn -E 'println|System\.(out|err)|printStackTrace|java\.util\.logging|Logger|HttpLoggingInterceptor|TODO|FIXME|&(lt|gt|amp|quot|#x?[0-9A-Fa-f]+);' src/main/kotlin; then
  echo "openapi-generator wrote a line that logs, a marker or an HTML entity: see how to leave it out." >&2
  exit 1
fi

cat > "$sources/ApiVersion.kt" <<EOF
/* Generated by scripts/generate.sh from openapi.json's info.version and server, and the version
   openapi-generator.yaml gives the SDK. Do not edit. */

package com.xiphub.xipdrive.sdk.kotlin

/** The version of XipDrive's API this SDK is made from, and where it answers. */
internal object ApiVersion {
    const val API_VERSION: String = "$version"
    const val SDK_VERSION: String = "$sdk"
    const val ORIGIN: String = "$origin"
}
EOF
