# R8 rules of AirNox Vault: every class and member the native library looks up by name is kept here. No Kotlin code
# calls them, so without a rule R8 would drop them and the lookup would fail in a release build only.

# Names stay as written: UiMessage tells the app's own exceptions by their package, logs and crash reports name classes,
# and the native code looks classes up by name. Unused code is still removed.
-dontobfuscate

# The session's snapshots, constructed by the native library.
-keep class app.airnox.vault.transport.SapSession$PendingSignature { <init>(...); }
-keep class app.airnox.vault.transport.SapSession$PendingVerify { <init>(...); }
-keep class app.airnox.vault.transport.SapSession$ScreenedOperation { <init>(...); }
-keep class app.airnox.vault.transport.SapSession$ScreenedTransaction { <init>(...); }
-keep class app.airnox.vault.transport.SapSession$BroadcastReceipt { <init>(...); }

# The paired desktops, built through the peerFromNative factory.
-keep class app.airnox.vault.transport.NativePeerStore$Peer { <init>(...); }
-keepclassmembers class app.airnox.vault.transport.NativePeerStore {
    public static ** peerFromNative(...);
}

# A QR symbol drawn and a QR symbol read, each built through a factory that names its class.
-keep class app.airnox.vault.transport.QrSymbol
-keep class app.airnox.vault.transport.QrRead
-keepclassmembers class app.airnox.vault.transport.SapQrCodec {
    public static ** symbolFromNative(...);
    public static ** readFromNative(...);
}

# Thrown by the native library through the String constructor. A class R8 dropped would leave a pending Error, which a
# catch (Exception) misses.
-keep class app.airnox.vault.crypto.EntropyUnavailableException { <init>(...); }
-keep class app.airnox.vault.crypto.KdfMemoryException { <init>(...); }
-keep class app.airnox.vault.journal.JournalKeyUnavailableException { <init>(...); }

# The address book's and the contact book's records, built through factories.
-keep class app.airnox.vault.wallet.NativeAddressBook
-keep class app.airnox.vault.wallet.NativeAddressBook$Record
-keep class app.airnox.vault.wallet.NativeAddressBook$LabelRecord
-keepclassmembers class app.airnox.vault.wallet.NativeAddressBook {
    public static ** recordFromNative(...);
    public static ** labelFromNative(...);
}
-keep class app.airnox.vault.wallet.NativeContactBook
-keep class app.airnox.vault.wallet.NativeContactBook$Contact
-keepclassmembers class app.airnox.vault.wallet.NativeContactBook {
    public static ** contactFromNative(...);
}
