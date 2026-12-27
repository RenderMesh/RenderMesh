package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.scene.Appearance
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import kotlin.random.Random

internal fun listingChecks() {
    selectionAndScroll()
    val random = Random(58179)
    val listing = SceneList()
    val entries = mutableListOf(
        Placement(9, "Oak", group = "树林/东", origin = doubleArrayOf(1.0, 0.0, 0.0)),
        Placement(3, "oAk", Category.BLOCK, Appearance("林地/oak.glb")),
        Placement(7, "OAK", Category.ITEM, target = "minecraft:oak_sign"),
        Placement(2, "松树", Category.DEBUG, Appearance("model.glb", texture = "excluded.png")),
        Placement(8, "a~", group = "树苗"),
        Placement(6, "b_", target = "北门"),
    )
    entries[0].values[0] = 12.0
    entries[1].values[1] = -4.0
    entries[2].values[2] = 20.0
    for (id in 11L..30L) {
        entries += Placement(
            id, listOf("Oak", "松树", "Rock", "石头").random(random), Category.entries.random(random),
            Appearance("models/${id % 4}.glb"), origin = DoubleArray(3) { random.nextInt(-8, 9).toDouble() },
            target = "slot_${id % 3}", group = "林地/${id % 2}",
        )
    }

    var revision = 1L
    var byName = false
    var scope: Category? = null
    var filter = ""
    var anchors = emptyMap<Long, DoubleArray>()
    var previous: Pair<Category?, String>? = null
    var step = 0

    fun select(ids: Set<Long>) {
        val current = entries.associateBy { it.id }
        listing.bind(ids, current::get)
        anchors = entries.filter { it.id in ids && it.category != Category.ITEM }.associate {
            it.id to (anchors[it.id] ?: it.origin.copyOf())
        }
    }

    fun distance(item: Placement): Double {
        val origin = anchors[item.id] ?: doubleArrayOf(item.x, item.y, item.z)
        val x = origin[0] - listing.eye.x
        val y = origin[1] - listing.eye.y
        val z = origin[2] - listing.eye.z
        return x * x + y * y + z * z
    }

    fun verify(draft: String? = null) {
        val query = draft ?: filter
        val keys = scope to query
        val expectedScroll = if (previous == keys) listing.scroll.offset else 0
        previous = keys
        val matches = entries.filter { item ->
            (scope == null || scope == item.category) &&
                listOf(item.name, item.group, item.target, item.look.model).any { query.lowercase() in it.lowercase() }
        }
        val expected = if (byName) matches.sortedBy { it.name.lowercase() }
            else matches.sortedWith(compareBy(::distance).thenBy { it.id })
        listing.filter = filter
        listing.scope = scope
        if (draft == null) listing.update(entries, revision, byName)
        else listing.update(entries, revision, byName, draft)
        val context = "step=${step++} version=$revision scope=$scope query=$query byName=$byName"
        check(listing.filter == filter && listing.scope == scope && listing.category == (scope ?: Category.WORLD)) { context }
        check(listing.scroll.offset == expectedScroll) { "$context offset=${listing.scroll.offset} expected=$expectedScroll" }
        val actual = listing.rows
        check(actual.size == expected.size && expected.indices.all { actual[it] === expected[it] }) {
            "$context actual=${actual.map { it.id }} expected=${expected.map { it.id }}"
        }
        for (item in entries) check(listing.indexOf(item) == expected.indexOfFirst { it.id == item.id }) { context }
        listing.scroll.measure(actual.size, 3)
    }

    verify()
    listing.scroll.move(6)
    verify()
    select(setOf(9L))
    verify()
    select(setOf(9L, 3L, 7L))
    verify()
    entries[0].origin[0] = 100.0
    revision++
    select(setOf(3L, 9L))
    verify()
    select(emptySet())
    verify()
    byName = true
    verify()
    filter = "o"
    val queries = listOf("o", "oa", "OAk", "oak_", "oak_s", "oak", "o", "", "树", "树林", "树林/东",
        "树", "林地", ".GLB", "北门", "a~", "b_", "excluded", "Oak树林", "")
    for (query in queries) verify(query)
    for (category in Category.entries) {
        scope = category
        verify()
    }
    scope = null
    filter = ""
    verify()
    entries.reverse()
    revision++
    verify()

    repeat(420) {
        when (random.nextInt(12)) {
            0 -> scope = (Category.entries + null).random(random)
            1 -> filter = queries.random(random)
            2 -> byName = !byName
            3 -> listing.eye.set(random.nextInt(-8, 9).toDouble(), 1.5, random.nextInt(-8, 9).toDouble())
            4 -> select(entries.shuffled(random).take(random.nextInt(5)).map { it.id }.toSet())
            5 -> {
                val index = random.nextInt(entries.size)
                val old = entries[index]
                entries[index] = old.copy(name = entries.random(random).name, group = "树林/$it")
                revision++
            }
            6 -> {
                entries.random(random).values[random.nextInt(3)] += 2.5
                revision++
            }
            7 -> {
                entries.shuffle(random)
                revision++
            }
            8 -> listing.scroll.move(random.nextInt(entries.size))
            9 -> verify(queries.random(random))
            10 -> select(emptySet())
            else -> filter = ""
        }
        verify()
    }

    scope = null
    filter = ""
    byName = false
    select(entries.map { it.id }.toSet())
    verify()
    listing.scroll.move(5)
    listing.reset()
    check(listing.rows.isEmpty() && listing.scope == null && listing.filter.isEmpty() && listing.scroll.offset == 0)
    anchors = emptyMap()
    entries.clear()
    entries += Placement(9, "新场景", origin = doubleArrayOf(200.0, 0.0, 0.0))
    entries += Placement(3, "松树")
    verify()
    entries.clear()
    revision++
    verify()
}

private fun selectionAndScroll() {
    val items = List(10000) { i ->
        val x = if (i == 0) -1.0 else i.toDouble()
        Placement(i + 1L, "oak-$i", origin = doubleArrayOf(x, 0.0, 0.0))
    }
    val listing = SceneList()
    listing.update(items, 1, false)
    check(listing.rows[0].id == 1L)
    listing.eye.x = .01
    listing.update(items, 1, false)
    check(listing.rows[0].id == 1L)
    listing.bind(setOf(2L)) { items[it.toInt() - 1] }
    listing.update(items, 1, false)
    check(listing.rows[0].id == 2L)
    val reads = object : AbstractCollection<Placement>() {
        override val size = items.size
        override fun iterator(): Iterator<Placement> = error("Unchanged selection or narrower query scanned source again")
    }
    listing.update(reads, 1, false, "oak")
    listing.scroll.measure(items.size, 12)
    listing.scroll.move(9500)
    val visible = listing.rows[9500]
    listing.filter = "oak"
    listing.update(reads, 1, false)
    check(listing.rows[listing.scroll.offset] === visible)
    listing.bind(setOf(visible.id)) { items[it.toInt() - 1] }
    listing.update(reads, 1, false)
    check(listing.indexOf(visible) == 9500)
    listing.scope = Category.WORLD
    listing.update(reads, 1, false)
    check(listing.scroll.offset == 0 && listing.filter == "oak")
    listing.update(reads, 1, false, "oak-999")
    check(listing.rows.size == 11)
}
