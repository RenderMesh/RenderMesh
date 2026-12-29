package io.github.micheanl.rendermesh.preview

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.library.assetBrowserTest
import io.github.micheanl.rendermesh.preview.library.modelImportTest
import io.github.micheanl.rendermesh.preview.material.materialControls
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.combine.toolRailChecks
import io.github.micheanl.rendermesh.preview.ui.panels.debugChecks
import io.github.micheanl.rendermesh.preview.ui.panels.inspectorTransformTest
import io.github.micheanl.rendermesh.preview.ui.panels.listingChecks
import io.github.micheanl.rendermesh.preview.ui.panels.projectMenuTest
import io.github.micheanl.rendermesh.preview.viewport.*

fun main(args: Array<String>) {
    if ("--benchmark" in args) EditorBenchmark.main(args)
    commandChecks()
    editorLayoutChecks()
    popupChecks()
    keycapChecks()
    colorPickerChecks()
    transitionChecks()
    tintChecks()
    spriteBoxChecks()
    scaleChecks()
    listingChecks()
    toolRailChecks()
    panelSurfaceChecks()
    feedbackChecks()
    assetBrowserTest()
    editCommandChecks()
    inspectorTransformTest()
    directTransformTest()
    controlChecks()
    placementReplayChecks()
    transformInteractionChecks()
    gizmoReplayChecks()
    editorHistoryTests()
    modelImportTest()
    materialControls()
    replayChecks()
    replayNavigationTest()
    cameraReplayTest()
    projectMenuTest()
    spectatorSessionChecks()
    cameraMotionTest()
    viewportCameraTest()
    replayInvariants()
    recoveryChecks()
    debugChecks()
    gizmoChecks()
    propertyCommandChecks()
    surfaceQueryChecks()
}
