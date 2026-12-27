from hashlib import sha256
import json
from pathlib import Path
import shutil
import sys
import tomllib
from xml.etree import ElementTree as xml
from zipfile import ZIP_DEFLATED, ZipFile

GROUP = "io.github.rendermesh"
REPOSITORY = "https://github.com/RenderMesh/RenderMesh"
LIBRARIES = {"linux": "librendermesh.so", "macos": "librendermesh.dylib", "windows": "librendermesh.dll"}
PLATFORMS = {
    f"META-INF/natives/{system}-{arch}/{library}"
    for system, library in LIBRARIES.items()
    for arch in ("x86_64", "aarch64")
}


def digest(file):
    return sha256(file.read_bytes()).hexdigest()


def check_jar(path, mod, version):
    with ZipFile(path) as jar:
        names = set(jar.namelist())
        info = json.loads(jar.read("fabric.mod.json"))
        if (info["id"], info["version"], info["license"]) != (mod, version, "MIT"):
            raise ValueError(f"Unexpected metadata in {path}")
        if jar.read("LICENSE") != Path("LICENSE").read_bytes() or jar.testzip():
            raise ValueError(f"Invalid archive or license in {path}")
        if mod == "rendermesh":
            binaries = {n for n in names if n.endswith((".so", ".dll", ".dylib"))}
            if binaries != PLATFORMS:
                raise ValueError(f"Native library mismatch: {sorted(binaries ^ PLATFORMS)}")
            for name in binaries:
                native = jar.read(name)
                if not native or sha256(native).hexdigest() != jar.read(name + ".sha256").decode().strip():
                    raise ValueError(f"Invalid native library: {name}")
            jar.getinfo("META-INF/licenses/native-notices.txt")
        else:
            included = {i["file"] for i in info["jars"]}
            if not included or included != {n for n in names if n.endswith(".jar")}:
                raise ValueError("Preview runtime does not match fabric.mod.json")
            jar.getinfo("META-INF/licenses/Combine-NOTICE.txt")
        return info


def write_pom(file, artifact, version, name):
    pom = xml.Element("project", xmlns="http://maven.apache.org/POM/4.0.0")
    for key, text in dict(modelVersion="4.0.0", groupId=GROUP, artifactId=artifact,
                          version=version, name=name, url=REPOSITORY).items():
        xml.SubElement(pom, key).text = text
    license_node = xml.SubElement(xml.SubElement(pom, "licenses"), "license")
    xml.SubElement(license_node, "name").text = "MIT License"
    xml.SubElement(license_node, "url").text = "https://opensource.org/license/mit/"
    scm = xml.SubElement(pom, "scm")
    xml.SubElement(scm, "url").text = REPOSITORY
    xml.SubElement(scm, "tag").text = f"v{version}"
    if artifact == "rendermesh-preview":
        dep = xml.SubElement(xml.SubElement(pom, "dependencies"), "dependency")
        xml.SubElement(dep, "groupId").text = GROUP
        xml.SubElement(dep, "artifactId").text = "rendermesh"
        xml.SubElement(dep, "version").text = version
    xml.indent(pom)
    xml.ElementTree(pom).write(file, encoding="utf-8", xml_declaration=True)


def sources(file, root):
    with ZipFile(file, "w", ZIP_DEFLATED) as jar:
        jar.write("LICENSE", "META-INF/LICENSE")
        for lang, ext in [("java", "java"), ("kotlin", "kt"), ("rust", "rs")]:
            directory = root / lang
            for path in sorted(directory.rglob(f"*.{ext}")):
                jar.write(path, path.relative_to(directory))


def package(core, preview, out):
    version = tomllib.loads(Path("Cargo.toml").read_text())["package"]["version"]
    metadata = check_jar(core, "rendermesh", version)
    editor = check_jar(preview, "rendermesh_preview", version)
    if editor["depends"]["rendermesh"] != f">={version}":
        raise ValueError("Preview dependency is out of sync")
    game = metadata["depends"]["minecraft"].removeprefix("~")
    maven = out / "maven"
    maven.mkdir(parents=True, exist_ok=True)
    assets = []
    for jar, info, root in [(core, metadata, Path(".")), (preview, editor, Path("preview"))]:
        artifact = info["id"].replace("_", "-")
        asset = out / f"{artifact}-fabric-mc{game}-{version}.jar"
        shutil.copyfile(jar, asset)
        assets.append(asset)
        write_pom(maven / f"{artifact}.pom", artifact, version, info["name"])
        sources(maven / f"{artifact}-sources.jar", root / "src/main")
    (out / "SHA256SUMS").write_text("".join(f"{digest(f)}  {f.name}\n" for f in assets))


if __name__ == "__main__":
    package(*map(Path, sys.argv[1:]))
