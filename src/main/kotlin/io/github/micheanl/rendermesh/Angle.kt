package io.github.micheanl.rendermesh

@JvmInline
value class Angle private constructor(val radians: Double) : Comparable<Angle> {
    init {
        require(radians.isFinite()) { "Angle must be finite" }
    }

    val degrees: Double get() = Math.toDegrees(radians)

    operator fun unaryMinus() = Angle(-radians)
    operator fun plus(other: Angle) = Angle(radians + other.radians)
    operator fun minus(other: Angle) = Angle(radians - other.radians)

    override fun compareTo(other: Angle): Int = radians.compareTo(other.radians)

    companion object {
        val Int.degrees: Angle get() = toDouble().degrees
        val Float.degrees: Angle get() = toDouble().degrees
        val Double.degrees: Angle get() = Angle(Math.toRadians(this))
        val Int.radians: Angle get() = toDouble().radians
        val Float.radians: Angle get() = toDouble().radians
        val Double.radians: Angle get() = Angle(this)
    }
}
