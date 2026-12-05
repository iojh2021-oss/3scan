package com.scan3.app

enum class ViewMode { CAMERA, CLOUD, FREE }

/** All tunable scan parameters in one place (they are also written into the diagnostics report). */
object Cfg {
    const val VOXEL = 0.03f          // 3 cm point grid
    const val GRID = 0.10f           // 10 cm radar-map cell
    const val MIN_DEPTH = 0.3f       // m
    const val MAX_DEPTH = 4.5f       // m  (depth error grows with distance)
    const val MIN_CONF = 110         // 0..255 raw-depth confidence threshold
    const val STEP = 2               // sample every 2nd depth pixel
    const val MAX_POINTS = 1_500_000
    const val INTERVAL_MS = 100L     // integrate depth at most 10x per second
    const val BAND_DOWN = 0.6f       // radar shows obstacles from phone height -0.6 m ...
    const val BAND_UP = 0.4f         // ... to +0.4 m
}
