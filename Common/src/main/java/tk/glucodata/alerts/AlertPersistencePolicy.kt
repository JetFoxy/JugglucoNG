package tk.glucodata.alerts

object AlertPersistencePolicy {
    fun ringsUntilAcknowledged(persistent: Boolean): Boolean = persistent
    fun vibrationRepeatIndex(persistent: Boolean): Int = if (persistent) 0 else -1
    fun schedulesAutomaticStop(persistent: Boolean): Boolean = !persistent
    fun allowsMediaButtonStop(persistent: Boolean): Boolean = !persistent
}
