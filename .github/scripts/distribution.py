import json
import shutil
import struct
import sys
import tomllib
from hashlib import sha256
from pathlib import Path
from xml.etree import ElementTree as xml
from zipfile import ZIP_DEFLATED, ZipFile

GROUP = "io.github.rendermesh"
REPOSITORY = "https://github.com/RenderMesh/RenderMesh"
LIBRARIES = {
    "linux": "librendermesh.so",
    "macos": "librendermesh.dylib",
    "windows": "librendermesh.dll",
}
PLATFORMS = {
    f"META-INF/natives/{system}-{arch}/{library}"
    for system, library in LIBRARIES.items()
    for arch in ("x86_64", "aarch64")
}
ELF_MACHINES = {"linux-x86_64": 62, "linux-aarch64": 183}
MAX_GLIBC = (2, 28)
LINUX_NEEDED = {
    "ld-linux-aarch64.so.1",
    "ld-linux-x86-64.so.2",
    "libc.so.6",
    "libdl.so.2",
    "libm.so.6",
    "libpthread.so.0",
    "librt.so.1",
}


def cstring(table, offset):
    return table[offset : table.index(0, offset)].decode("ascii")


def check_linux_elf(name, data):
    if len(data) < 64 or data[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"Invalid ELF64 binary: {name}")
    machine = struct.unpack_from("<H", data, 18)[0]
    if ELF_MACHINES.get(Path(name).parent.name) != machine:
        raise ValueError(f"Unexpected ELF architecture in {name}: {machine}")
    shoff = struct.unpack_from("<Q", data, 40)[0]
    shentsize, shnum = struct.unpack_from("<HH", data, 58)
    sections = [
        struct.unpack_from("<IIQQQQIIQQ", data, shoff + index * shentsize)
        for index in range(shnum)
    ]
    has_dynamic = False
    has_verneed = False
    for section in sections:
        sh_type = section[1]
        sh_offset, sh_size, sh_link, sh_info = section[4:8]
        sh_entsize = section[9]
        if sh_type == 6:
            has_dynamic = True
            _, _, _, _, str_off, str_size, *_ = sections[sh_link]
            strings = data[str_off : str_off + str_size]
            step = sh_entsize or 16
            for pos in range(sh_offset, sh_offset + sh_size, step):
                tag, value = struct.unpack_from("<qQ", data, pos)
                if tag == 0:
                    break
                if tag == 1:
                    dependency = cstring(strings, value)
                    if dependency not in LINUX_NEEDED:
                        raise ValueError(
                            f"Unexpected Linux dependency in {name}: {dependency}"
                        )
        elif sh_type == 0x6FFFFFFE:
            has_verneed = True
            _, _, _, _, str_off, str_size, *_ = sections[sh_link]
            strings = data[str_off : str_off + str_size]
            entry = sh_offset
            for _ in range(sh_info):
                _, count, _, aux_offset, next_offset = struct.unpack_from(
                    "<HHIII", data, entry
                )
                aux = entry + aux_offset
                for _ in range(count):
                    _, _, _, vna_name, vna_next = struct.unpack_from(
                        "<IHHII", data, aux
                    )
                    version = cstring(strings, vna_name)
                    if version.startswith("GLIBC_"):
                        suffix = version.removeprefix("GLIBC_")
                        parts = suffix.split(".")
                        if (
                            not all(part.isdigit() for part in parts)
                            or tuple(int(part) for part in parts[:2]) > MAX_GLIBC
                        ):
                            raise ValueError(
                                f"Unsupported glibc version in {name}: {version}"
                            )
                    if not vna_next:
                        break
                    aux += vna_next
                if not next_offset:
                    break
                entry += next_offset
    if not has_dynamic or not has_verneed:
        raise ValueError(f"Missing ELF metadata in {name}")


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
                raise ValueError(
                    f"Native library mismatch: {sorted(binaries ^ PLATFORMS)}"
                )
            for name in binaries:
                native = jar.read(name)
                if (
                    not native
                    or sha256(native).hexdigest()
                    != jar.read(name + ".sha256").decode().strip()
                ):
                    raise ValueError(f"Invalid native library: {name}")
                if name.endswith(".so"):
                    check_linux_elf(name, native)
            jar.getinfo("META-INF/licenses/native-notices.txt")
        else:
            included = {i["file"] for i in info["jars"]}
            if not included or included != {n for n in names if n.endswith(".jar")}:
                raise ValueError("Preview runtime does not match fabric.mod.json")
            jar.getinfo("META-INF/licenses/Combine-NOTICE.txt")
        return info


def write_pom(file, artifact, version, name):
    pom = xml.Element("project", xmlns="http://maven.apache.org/POM/4.0.0")
    fields = {
        "modelVersion": "4.0.0",
        "groupId": GROUP,
        "artifactId": artifact,
        "version": version,
        "name": name,
        "url": REPOSITORY,
    }
    for key, text in fields.items():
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
    for jar, info, root in [
        (core, metadata, Path(".")),
        (preview, editor, Path("preview")),
    ]:
        artifact = info["id"].replace("_", "-")
        asset = out / f"{artifact}-fabric-mc{game}-{version}.jar"
        shutil.copyfile(jar, asset)
        assets.append(asset)
        write_pom(maven / f"{artifact}.pom", artifact, version, info["name"])
        sources(maven / f"{artifact}-sources.jar", root / "src/main")
    (out / "SHA256SUMS").write_text("".join(f"{digest(f)}  {f.name}\n" for f in assets))


if __name__ == "__main__":
    package(*map(Path, sys.argv[1:]))
