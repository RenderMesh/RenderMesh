package io.github.micheanl.rendermesh.ffm

import java.nio.file.Files

internal fun nativeLibraryDiagnostics() {
    val invalid = Files.createTempFile("rendermesh-invalid-", ".bin")
    try {
        Files.writeString(invalid, "invalid")
        val failure = runCatching { NativeLibrary.openLibrary(invalid) }.exceptionOrNull()
        check(failure is UnsatisfiedLinkError) { "Expected UnsatisfiedLinkError, got $failure" }
        check(failure.message?.contains(invalid.toAbsolutePath().toString()) == true) {
            "Unexpected error message: ${failure.message}"
        }
        check(failure.suppressed.singleOrNull() is IllegalArgumentException) {
            "Expected suppressed IllegalArgumentException, got ${failure.suppressed.contentToString()}"
        }
    } finally {
        Files.deleteIfExists(invalid)
    }
}
