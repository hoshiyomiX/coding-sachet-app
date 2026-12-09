package app.codingsachet.core

/** Android supplies the actual PowerManager lock; idle bridges hold no lease. */
class ActiveWorkLock(private val isHeld: () -> Boolean, private val acquire: (Long) -> Unit, private val release: () -> Unit) {
    private val leaseMillis = 16 * 60 * 1000L

    fun update(active: Boolean) {
        if (active && !isHeld()) acquire(leaseMillis)
        if (!active && isHeld()) release()
    }

    /** Extend an active lease without changing the active/idle state. */
    fun renew() {
        if (isHeld()) {
            release()
            acquire(leaseMillis)
        }
    }
}
