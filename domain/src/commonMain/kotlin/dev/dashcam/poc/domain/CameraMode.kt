package dev.dashcam.poc.domain

/** [key] is what gets stored; it must never change. */
enum class CameraMode(val key: String) {
    RearOnly("rear"),
    FrontAndRear("front_and_rear"),
}

/** How both pictures share the one video. [key] is what gets stored; it must never change. */
enum class DualLayout(val key: String) {
    /** The road fills the picture, with the front camera in a corner. */
    Inset("inset"),

    /** Next to each other, both complete. */
    Split("split"),
}
