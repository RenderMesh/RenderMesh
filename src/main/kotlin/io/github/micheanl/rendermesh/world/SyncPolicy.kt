package io.github.micheanl.rendermesh.world

data class SyncPolicy @JvmOverloads constructor(
    val deformationBytesPerTick: Int = Int.MAX_VALUE,
    val fullRateDistance: Double = Double.POSITIVE_INFINITY,
    val distantInterval: Int = 1,
) {
    init {
        require(deformationBytesPerTick > 0 && fullRateDistance >= 0 && distantInterval >= 1)
    }

    internal val limited get() = deformationBytesPerTick < Int.MAX_VALUE ||
        fullRateDistance.isFinite() && distantInterval > 1

    companion object {
        @JvmField
        val FULL = SyncPolicy()
    }
}
