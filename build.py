"""Build the standalone Phoenix GR Addon from source, without signing or device access."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parent
RUNTIME = ROOT / "runtime/src/main/java"
MAIN = ROOT / "addon/src/main"
ASSETS = MAIN / "assets"


def run(*args, **kwargs):
    subprocess.run([str(arg) for arg in args], check=True, **kwargs)


def snapshot(path, files, root):
    with zipfile.ZipFile(path, "w") as archive:
        for file in sorted(files):
            archive.write(file, file.relative_to(root).as_posix())


def javac_dex(java, javac, android, tools, source_dirs, stub_dir, stage, classpath=()):
    classes = stage / "classes"
    classes.mkdir()
    source_files = [p for folder in source_dirs for p in folder.rglob("*.java")]
    if not source_files:
        raise ValueError("No Java compile sources")
    stubs = [p for p in stub_dir.rglob("*.java")] if stub_dir else []
    compile_path = os.pathsep.join(str(path) for path in (android, *classpath))
    run(javac, "-encoding", "UTF-8", "-g:none", "--release", "8", "-classpath", compile_path,
        "-d", classes, *sorted(source_files + stubs))
    out_jar = stage / "runtime.jar"
    runtime = list((classes / "org/phoenixpersonal/gr").rglob("*.class"))
    if not runtime:
        raise ValueError("No project runtime classes")
    snapshot(out_jar, runtime, classes)
    dex = stage / "dex"
    dex.mkdir()
    d8_classpath = list(classpath)
    if stubs:
        stub_output = stage / "compile-stubs.jar"
        snapshot(stub_output, (classes / "de/robv/android/xposed").rglob("*.class"), classes)
        d8_classpath.append(stub_output)
    run(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--release",
        "--lib", android, "--min-api", "31",
        *(arg for path in d8_classpath for arg in ("--classpath", path)), "--output", dex, out_jar)
    assembled = dex / "classes.dex"
    if sorted(p.name for p in dex.glob("*.dex")) != ["classes.dex"]:
        raise ValueError("Expected exactly one DEX from a compilation unit")
    return assembled, [p.relative_to(classes).as_posix() for p in sorted(runtime)]


def test(java, javac, folder):
    tests = sorted((ROOT / "tests").glob("*.java"))
    run(javac, "-encoding", "UTF-8", "--release", "17", "-sourcepath", RUNTIME,
        "-d", folder, *tests)
    atlas = ASSETS / "pe02"
    for name, args in [
        ("CoreTest", [atlas]),
        ("ColorProbe", []),
        ("org.phoenixpersonal.gr.color.RecipeProbe", [folder]),
        ("org.phoenixpersonal.gr.capture.PreviewRevisionsTest", [atlas / "gr3-pos.png", folder]),
    ]:
        run(java, "-Djava.awt.headless=true", "-cp", folder, name, *args)


def assemble(java, javac, sdk, suffix, tmp, output):
    android = sdk / "platforms/android-36/android.jar"
    tools = sdk / "build-tools/35.0.0"
    aapt, align = (tools / (name + suffix) for name in ("aapt2", "zipalign"))
    for file in (android, tools / "lib/d8.jar", aapt, align):
        if not file.is_file():
            raise FileNotFoundError(file)
    shared, addon = tmp / "runtime", tmp / "addon"
    shared.mkdir()
    addon.mkdir()
    dex, _ = javac_dex(java, javac, android, tools, [RUNTIME], None, shared)
    entry, _ = javac_dex(java, javac, android, tools, [MAIN / "java"],
                          ROOT / "addon/stubs", addon, (shared / "runtime.jar",))
    res = tmp / "compiled.zip"
    package = tmp / "res.apk"
    run(aapt, "compile", "--dir", MAIN / "res", "-o", res)
    run(aapt, "link", "-I", android, "--manifest", MAIN / "AndroidManifest.xml",
        "-A", ASSETS, "-o", package, res)
    raw = tmp / "unsigned.apk"
    with zipfile.ZipFile(package) as inp, zipfile.ZipFile(raw, "w") as out:
        for item in inp.infolist():
            out.writestr(item.filename, inp.read(item), compress_type=item.compress_type)
        out.write(dex, "classes.dex")
        out.write(entry, "classes2.dex")
    apk = tmp / "aligned.apk"
    run(align, "-f", "-P", "16", "4", raw, apk)
    run(align, "-c", "-P", "16", "4", apk)
    with zipfile.ZipFile(apk) as z:
        if z.testzip() is not None or len(z.namelist()) != len(set(z.namelist())):
            raise ValueError("Invalid ZIP or duplicate entries")
        if z.read("assets/xposed_init").strip() != b"org.phoenixpersonal.gr.xposed.CameraLoadEntry":
            raise ValueError("Unexpected entry point")
    shutil.copyfile(apk, output)
    print("Unsigned APK:", output)


def compare(apk):
    reference = json.loads((ROOT / "docs/40023.json").read_text("utf-8"))["payloadSha256"]
    with zipfile.ZipFile(apk) as z:
        actual = {n: hashlib.sha256(z.read(n)).hexdigest() for n in z.namelist()}
    changed = sorted(n for n in actual.keys() | reference.keys() if actual.get(n) != reference.get(n))
    if changed:
        raise SystemExit("Payload differs from 40023: " + ", ".join(changed))
    print("MATCH", len(actual), "payload entries (unsigned, signatures excluded)")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("target", choices=("test", "build", "verify"))
    cli.add_argument("--jdk", type=Path, default=os.getenv("JAVA_HOME"))
    cli.add_argument("--sdk", type=Path, default=os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT"))
    args = cli.parse_args()
    out = ROOT / "build"
    out.mkdir(exist_ok=True)
    apk = out / "Phoenix-GR-40023-unsigned.apk"
    if args.target == "verify":
        compare(apk)
        return
    if not args.jdk:
        cli.error("Set JAVA_HOME or supply --jdk")
    suffix = ".exe" if os.name == "nt" else ""
    java, javac = (args.jdk / "bin" / (tool + suffix) for tool in ("java", "javac"))
    with tempfile.TemporaryDirectory(dir=out) as stage:
        if args.target == "test":
            test(java, javac, Path(stage))
        elif args.sdk:
            assemble(java, javac, args.sdk, suffix, Path(stage), apk)
        else:
            cli.error("Set ANDROID_HOME or supply --sdk")


if __name__ == "__main__":
    main()
