package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.Invocation
import io.github.micheanl.rendermesh.preview.commands.parseCommands
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.EditorProjects
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.projectTitleFits
import java.nio.file.Files

internal fun projectMenuTest() {
    objectListingReset()
    val names = ProjectTitles(listOf("D", "B", "C", "D"))
    check(names.ordered.toList() == listOf("D", "B", "C"))
    for (titles in listOf(names, ProjectTitles(emptyList()), ProjectTitles(listOf("B", "", "B")))) {
        for (name in titles.ordered + listOf("", "missing")) {
            val (choices, index) = titles.projectChoices(name)
            check(choices.first() == "" && choices.drop(1) == titles.ordered.filter(String::isNotEmpty))
            check(choices[index] == name.takeIf { it in titles.ordered }.orEmpty())
        }
    }
    check(names.suggest("New project") == "New project")
    val long = "图".repeat(82)
    val suffixed = "图".repeat(81) + " 2"
    check(projectTitleFits(long) && !projectTitleFits(long + "a") && !projectTitleFits("a".repeat(97)))
    check(ProjectTitles(listOf(long)).suggest("$long 副本") == suffixed)
    check(ProjectTitles(listOf("a".repeat(96))).suggest("a".repeat(97)) == "a".repeat(94) + " 2")
    val unsafe = replayCopy("recording", "not valid; delete", 3)
    check(parseCommands(unsafe.text) == listOf(unsafe))
    val root = Files.createTempDirectory("rendermesh-project-menu")
    try {
        val projects = EditorProjects(root.resolve("world.json"))
        check(runCatching { projects.open(long + "a", create = true) }.isFailure)
        check(projects.names().isEmpty())
        val name = "海港 日落"
        projects.open(name, create = true)
        projects.open("$name 2", create = true)
        val destination = ProjectTitles(projects.names()).suggest(name)
        check(destination == "$name 3")
        val start = Invocation("replay", listOf("start", name))
        projects.replay(parseCommands(start.text).single().args)
        projects.document.transaction("Seed") { add(Placement()) }
        projects.replay(listOf("stop"))
        val initial = replayCopy(name, destination, 0)
        projects.replay(parseCommands(initial.text).single().args)
        check(projects.name == destination && projects.document.entries.isEmpty())
        val full = replayCopy(name, suffixed, null)
        projects.replay(parseCommands(full.text).single().args)
        check(projects.name == suffixed && projects.document.entries.size == 1)
        projects.document.transaction("Move") { move(.5, 0.0, 0.0) }
        projects.reopen()
        check(projects.document.entries.getValue(1).x == .5)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun objectListingReset() {
    val listing = SceneList()
    val items = listOf(Placement(1, "B"), Placement(2, "item", Category.ITEM), Placement(3, "a"))
    listing.update(items, 1, true)
    check(listing.rows.map { it.id } == listOf(3L, 1L, 2L))
    listing.scope = Category.ITEM
    listing.update(items, 1, false)
    check(listing.rows.single().id == 2L && listing.category == Category.ITEM)
    listing.scope = null
    listing.update(items, 1, false)
    check(listing.category == Category.WORLD && listing.rows.size == 3)
    listing.scope = Category.BLOCK
    listing.filter = "old"
    listing.scroll.measure(40, 3)
    listing.scroll.move(30)
    listing.reset()
    check(listing.scroll.offset == 0 && listing.category == Category.WORLD && listing.filter.isEmpty())
    listing.update(items, 1, false)
    check(listing.rows.map { it.id } == listOf(1L, 2L, 3L))
}
