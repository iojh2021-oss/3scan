package com.scan3.app

/** Compact open-addressing hash map: voxel key -> (gray 8 bit | count 8 bit). ~12 bytes per voxel. */
class VoxelMap(private val maxPoints: Int) {
    companion object {
        const val EMPTY = -1L
        private const val OFF = 1 shl 20
        const val LIMIT = OFF - 1

        fun key(ix: Int, iy: Int, iz: Int): Long {
            val a = ix.coerceIn(-LIMIT, LIMIT) + OFF
            val b = iy.coerceIn(-LIMIT, LIMIT) + OFF
            val c = iz.coerceIn(-LIMIT, LIMIT) + OFF
            return (a.toLong() shl 42) or (b.toLong() shl 21) or c.toLong()
        }
        fun kx(k: Long) = ((k shr 42) and 0x1FFFFF).toInt() - OFF
        fun ky(k: Long) = ((k shr 21) and 0x1FFFFF).toInt() - OFF
        fun kz(k: Long) = (k and 0x1FFFFF).toInt() - OFF
        fun gray(v: Int) = v and 0xFF
        fun count(v: Int) = (v shr 8) and 0xFF
    }

    private var cap = 1 shl 16
    private var mask = cap - 1
    private var keys = LongArray(cap).also { it.fill(EMPTY) }
    private var vals = IntArray(cap)
    var size = 0
        private set
    var full = false
        private set

    private fun slot(k: Long): Int = (((k * -7046029254386353131L) ushr 32).toInt()) and mask

    /** Returns true when a NEW voxel was created. */
    fun add(key: Long, gray: Int): Boolean {
        var i = slot(key)
        while (true) {
            val k = keys[i]
            if (k == EMPTY) {
                if (size >= maxPoints) { full = true; return false }
                keys[i] = key
                vals[i] = (gray and 0xFF) or (1 shl 8)
                size++
                if (size * 2 > cap) grow()
                return true
            }
            if (k == key) {
                val v = vals[i]
                val c = (v shr 8) and 0xFF
                val g = v and 0xFF
                val ng = if (c < 16) (g * c + gray) / (c + 1) else g
                val nc = if (c < 255) c + 1 else c
                vals[i] = ng or (nc shl 8)
                return false
            }
            i = (i + 1) and mask
        }
    }

    private fun grow() {
        val oldK = keys
        val oldV = vals
        cap *= 2
        mask = cap - 1
        keys = LongArray(cap).also { it.fill(EMPTY) }
        vals = IntArray(cap)
        for (j in oldK.indices) {
            val k = oldK[j]
            if (k != EMPTY) {
                var i = slot(k)
                while (keys[i] != EMPTY) i = (i + 1) and mask
                keys[i] = k
                vals[i] = oldV[j]
            }
        }
    }

    fun forEach(block: (Long, Int) -> Unit) {
        for (i in 0 until cap) {
            val k = keys[i]
            if (k != EMPTY) block(k, vals[i])
        }
    }

    fun clear() {
        cap = 1 shl 16
        mask = cap - 1
        keys = LongArray(cap).also { it.fill(EMPTY) }
        vals = IntArray(cap)
        size = 0
        full = false
    }
}
