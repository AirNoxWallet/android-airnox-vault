package app.airnox.vault.wallet

/** Derives a wallet's id from the seed in the native library: the first 8 bytes of HASH160 of the root public key,
 * in lowercase hex. The desktop computes the same id, so both recognise the same wallet. The seed stays in native
 * memory. */
object WalletIdentity {
    init {
        System.loadLibrary("airnox_vault")
    }

    /** The `wi:` for a BIP-39 [mnemonic] with optional [passphrase]. Throws on an invalid mnemonic. */
    fun bip39(mnemonic: List<String>, passphrase: String): String =
        nativeWalletIdBip39(mnemonic.toTypedArray(), passphrase)

    /** The `wi:` for a raw HD seed ([seedHex], parsed exactly as the Desktop does). Throws on an invalid seed. */
    fun rawSeed(seedHex: String): String = nativeWalletIdRawSeed(seedHex)

    private external fun nativeWalletIdBip39(mnemonic: Array<String>, passphrase: String): String
    private external fun nativeWalletIdRawSeed(seedHex: String): String
}
