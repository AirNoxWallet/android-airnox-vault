package app.airnox.vault.device

/** One edit of a desktop's wallet grant: the wallets it adds ([share]) and the ones it takes off ([unshare]). It says
 * nothing about any other wallet, so an edit made on a screen older than the roster cannot put back a lost share. */
data class GrantChange(val share: Set<String> = emptySet(), val unshare: Set<String> = emptySet()) {

    /** [current] after this change. An id of [share] outside [held], the wallets this device holds now, is not added. An
     * id [current] already carries stays unless [unshare] names it. */
    fun appliedTo(current: Set<String>, held: Set<String>): Set<String> = current - unshare + share.intersect(held)
}
