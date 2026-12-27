package io.github.micheanl.rendermesh.io

data class ImportIssue(val kind: Kind, val message: String) {
    enum class Kind { REPAIRED, INCOMPLETE, MISSING_RESOURCE, INVALID_PRIMITIVE }
}
