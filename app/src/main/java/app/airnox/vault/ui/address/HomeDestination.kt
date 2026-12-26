package app.airnox.vault.ui.address

/** Destinations reachable from the workspace's navigation drawer, what does not deserve a bottom-bar tab, in the
 * drawer's order; each entry's word is in the drawer's layout. */
enum class HomeDestination {
    /** The HD address tree of the active wallet. */
    Addresses,

    /** The address book: the contacts a wallet keeps, other people's addresses by name. */
    Contacts,
    // Reconnecting without a card: this phone advertises a derived UUID that a paired desktop finds by itself. This
    // opens a status view, not a mode.
    WaitForDesktop,

    /** The action journal: what the person decided or did on this phone, newest first. */
    Journal,
    Settings,
}
