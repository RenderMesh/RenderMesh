set -euo pipefail

version=$(python3 -c 'import tomllib; print(tomllib.load(open("Cargo.toml", "rb"))["package"]["version"])')
tag="v$version"
notes=".github/releases/$tag.md"
test "$GITHUB_REF" = "refs/tags/$tag"
test -s "$notes"
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
(cd out/dist && sha256sum -c SHA256SUMS)

repository="https://maven.pkg.github.com/rendermesh/RenderMesh"
for id in rendermesh rendermesh-preview; do
  jars=("out/dist/$id-fabric-mc"*-"$version.jar")
  test "${#jars[@]}" -eq 1
  jar="${jars[0]}"
  test -s "$jar"
  path="$repository/io/github/rendermesh/$id/$version/$id-$version"
  saved="$RUNNER_TEMP/$id-existing.jar"
  status=$(curl --silent --show-error --location --retry 3 --user "$GITHUB_ACTOR:$GITHUB_TOKEN" \
    --output "$saved" --write-out '%{http_code}' "$path.jar")
  case "$status" in
    404)
      mvn --batch-mode --no-transfer-progress org.apache.maven.plugins:maven-deploy-plugin:3.1.4:deploy-file \
        -DrepositoryId=github -Durl="$repository" -Dfile="$jar" \
        -DpomFile="out/dist/maven/$id.pom" -Dsources="out/dist/maven/$id-sources.jar"
      ;;
    200) cmp "$saved" "$jar" ;;
    *) echo "Maven registry returned HTTP $status" >&2; exit 1 ;;
  esac
done

if ! gh release view "$tag" >/dev/null 2>&1; then
  gh release create "$tag" --verify-tag --draft --title "RenderMesh $version" --notes-file "$notes"
fi
if [ "$(gh release view "$tag" --json isDraft --jq .isDraft)" = true ]; then
  gh release upload "$tag" out/dist/*.jar out/dist/SHA256SUMS --clobber
  gh release edit "$tag" --draft=false --latest
fi
