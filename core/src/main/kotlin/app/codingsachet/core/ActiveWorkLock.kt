package app.codingsachet.core

/** Android supplies the actual PowerManager lock; idle bridges hold no lease. */
class ActiveWorkLock(private val isHeld: () -> Boolean, private val acquire: (Long) -> Unit, private val release: () -> Unit) {
    fun update(active: Boolean) {
        if (active && !isHeld()) acquire(16 * 60 * 1000L)
        if (!active && isHeld()) release()
    }
}
