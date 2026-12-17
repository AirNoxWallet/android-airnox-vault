package app.airnox.vault.transport

/** One wallet a session is opened with: its id, its seed mode ("bip39", "ton_mnemonic" or "raw_hd_seed") and its
 * cleaned name, which may be empty. */
data class ServedWallet(val wi: String, val seedMode: String, val name: String)
