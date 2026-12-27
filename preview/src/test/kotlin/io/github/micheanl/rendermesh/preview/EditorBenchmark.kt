package io.github.micheanl.rendermesh.preview

import io.github.micheanl.rendermesh.preview.library.*
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.panels.SceneList
import kotlin.random.Random

internal object EditorBenchmark {
    @JvmStatic
    fun main(args: Array<String>) {
        val rng = Random(129)
        val entries = List(10000) { i ->
            val name = "Tree_${rng.nextInt(90000)}"
            Placement(i + 1L, name, Category.entries[i % 3], Appearance("forest/pack${i % 37}/$name.glb"),
                origin = DoubleArray(3) { rng.nextDouble(-100.0, 100.0) }, group = "zone_${i % 100}")
        }
        val files = entries.map { AssetFile(it.look.model, AssetKind.MODEL, it.id, it.id) }
        val assets = AssetList(AssetKind.MODEL)
        assets.load(files)
        val tree = SceneList()
        val layout = EditorLayout(Viewport(960, 540, 1080, guiScale = 2))
        layout.show(Page.TREE)
        layout.measureObjects(entries.size, true)
        fun run(name: String, batch: Int, next: (Int) -> Long) {
            var sum = 0L
            val times = List(25) { n ->
                val start = System.nanoTime()
                repeat(batch) { sum = sum * 31 + next(n * batch + it) }
                (System.nanoTime() - start) / batch
            }.drop(10).sorted()
            println("$name,${times[7]},${times[14]},$sum")
        }
        fun update(name: Boolean = false, query: String = ""): Long {
            tree.update(entries, 1L, name, query)
            return tree.rows.size * 31L + (tree.rows.getOrNull(tree.rows.size / 2)?.id ?: 0L)
        }
        update()
        run("idle", 20000) { update() }
        run("orbit", 12) {
            tree.eye.set(it * .14, 0.0, 1.0)
            update()
        }
        val queries = listOf("T", "Tr", "Tre", "Tree", "Tree_", "Tree_6", "Tree_67", "Tree_678")
        run("type", 16) { update(query = queries[it % queries.size]) }
        run("assets", 8) {
            assets.search(queries[it % queries.size])
            assets.rows.size.toLong() + (assets.current?.path?.hashCode() ?: 0)
        }
        for (name in listOf(false, true)) {
            update(name)
            run(if (name) "select_name" else "select_distance", 12) { i ->
                val id = (i * 127L) % entries.size + 1
                tree.bind(setOf(id)) { entries[it.toInt() - 1] }
                update(name) + tree.indexOf(entries[id.toInt() - 1])
            }
        }
        run("geometry", 1000) { i -> (layout.field(i % 10).x + layout.row(i % layout.listRows).y).toLong() }
    }
}
