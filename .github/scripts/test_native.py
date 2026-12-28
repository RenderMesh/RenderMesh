import ctypes
import platform
import sys
import unittest
from pathlib import Path

from distribution import check_linux_elf

library = Path("out/bazel-bin/src/main/rust/librendermesh.so")


class NativeLibraryTest(unittest.TestCase):
    def test_linux_runtime_requirements(self):
        check_linux_elf(
            f"linux-{platform.machine()}/{library.name}", library.read_bytes()
        )

    def test_rejects_swapped_architectures(self):
        other = "aarch64" if platform.machine() == "x86_64" else "x86_64"
        with self.assertRaisesRegex(ValueError, "architecture"):
            check_linux_elf(f"linux-{other}/{library.name}", library.read_bytes())

    def test_kernel_abi(self):
        kernel = ctypes.CDLL(str(library.resolve()))
        kernel.abi_version.restype = ctypes.c_uint32
        self.assertEqual(kernel.abi_version(), 4)


if __name__ == "__main__":
    if len(sys.argv) > 1:
        library = Path(sys.argv.pop(1))
    unittest.main()
