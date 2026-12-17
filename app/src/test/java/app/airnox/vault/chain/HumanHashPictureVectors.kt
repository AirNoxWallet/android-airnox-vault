package app.airnox.vault.chain

// Expected values of the address picture, computed from the library's specification and its published vectors,
// never with the Kotlin library under test.
internal object HumanHashPictureVectors {
    class Look(val sizePx: Int, val sha256Rgba: String, val sha256Png: String)

    class ContrastRecord(val id: String, val backgroundRgb: Int, val backgroundAlpha: Int, val frameAlpha: Int, val pageRgb: Int, val figuresX100: Int, val frameX100: Int)

    class Surface(val colorName: String, val rgb: Int, val figuresX100: Int, val frameX100: Int)

    class Tag(val family: NetworkType, val address: String, val fingerprint: String, val tag: String, val source: String)

    const val LOOK_INPUT = "0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed"
    const val LOOK_FINGERPRINT = "e212927148fcf76f6669c244a0db08bdd4f36dc50a378f6a1a3fe472807e7852"
    const val LOOK_TAG = "TKS-PVH"
    val LOOK: List<Look> = listOf(
        Look(96, "d9236dfe428e5b9faedaed0512e994b96cd2b8ba5a3b257d2b8fe9cb360ff87e", "0bc2d777203a85950398aff0b9171b8fc0e7cbff77903c936b3e95322d595616"),
        Look(192, "5f278d6a628052e254b68c92883c6b9370d1a2733e67f5e0855b260ecc25d339", "f40401a1a0f4ba3ee31c8a38a3ebc90b702875dccf6eeb2c97b8dd15be3bb88d"),
    )

    // vectors.tsv r64: universal, 64 px, square, rounded, opaque white, frame alpha 255.
    const val LIBRARY_R64_FINGERPRINT = "9299f30d7be061b3f5b8faac253b287e99d3970534968ab28a9523f8f0e7d31e"
    const val LIBRARY_R64_SHA256_RGBA = "cd88a1aeea9dc30853f219a787797f2eaa2ef16c6d9d5b1691d3aa9d927adf97"
    const val LIBRARY_R64_SHA256_PNG = "a785cd09d72d38af2cf556a85538d93c690edc501d9c7d5888449d2b1e391d93"

    // vectors.tsv bitcoin-bech32 (text) and bitcoin-bech32-as-binary: one byte string, two kinds, two tags.
    const val LIBRARY_BECH32 = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
    const val LIBRARY_BECH32_TEXT_TAG = "BW4WXG"
    const val LIBRARY_BECH32_BINARY_TAG = "RF5YAZ"

    val CONTRAST_RECORDS: List<ContrastRecord> = listOf(
        ContrastRecord("c1", 0xFFFFFF, 255, 255, 0xFFFFFF, 300, 394),
        ContrastRecord("c2", 0x121212, 255, 255, 0xFFFFFF, 300, 474),
        ContrastRecord("c3", 0x000000, 255, 255, 0xFFFFFF, 336, 531),
        ContrastRecord("c4", 0xF2F2F2, 255, 255, 0xFFFFFF, 268, 352),
        ContrastRecord("c5", 0xF4ECD8, 255, 255, 0xFFFFFF, 254, 335),
        ContrastRecord("c6", 0xE3F0FB, 255, 255, 0xFFFFFF, 259, 340),
        ContrastRecord("c7", 0x9E9E9E, 255, 255, 0xFFFFFF, 112, 147),
        ContrastRecord("c8", 0x7A96C5, 255, 255, 0xFFFFFF, 100, 131),
        ContrastRecord("c9", 0x890AF0, 255, 255, 0xFFFFFF, 100, 157),
        ContrastRecord("c10", 0xC10445, 255, 255, 0xFFFFFF, 100, 157),
        ContrastRecord("c11", 0xD48200, 255, 255, 0xFFFFFF, 100, 131),
        ContrastRecord("c12", 0x0F1B2D, 255, 255, 0xFFFFFF, 276, 437),
        ContrastRecord("c13", 0x808080, 255, 255, 0xFFFFFF, 131, 100),
        ContrastRecord("c14", 0xFFFFFF, 255, 128, 0xFFFFFF, 300, 183),
        ContrastRecord("c15", 0xFFFFFF, 255, 0, 0xFFFFFF, 300, 100),
        ContrastRecord("c16", 0x000000, 0, 255, 0x121212, 300, 474),
        ContrastRecord("c17", 0x000000, 0, 128, 0x121212, 300, 208),
        ContrastRecord("c18", 0x000000, 0, 255, 0x9E9E9E, 112, 147),
        ContrastRecord("c19", 0xFFFFFF, 128, 255, 0x121212, 116, 112),
        ContrastRecord("c20", 0x123456, 64, 77, 0xFEDCBA, 145, 119),
        ContrastRecord("c21", 0x123456, 192, 200, 0x000000, 242, 289),
    )

    val SURFACE_CONTRAST: List<Surface> = listOf(
        Surface("dark_surface", 0x16181F, 284, 448),
        Surface("dark_surface_2", 0x101218, 300, 474),
        Surface("dark_bg_screen", 0x0D0E12, 309, 488),
        Surface("light_surface", 0xFFFFFF, 300, 394),
        Surface("light_bg_screen", 0xF5F6F9, 277, 365),
    )

    val TAGS: List<Tag> = listOf(
        Tag(NetworkType.EVM, "0xC33174305b192e3f1FB81d08E72d74E3A0B0455D", "7c71c9b10651dbb8e90d4e75c972afabd270448c9f6c7a654215f534a33efcba", "T9R-493", "synthetic 1"),
        Tag(NetworkType.EVM, "0x3De916C391Cacd55Afa2b42Ef974F09dCC9409Aa", "a28ecc915d672f6cd62ff73f8c03fd5c475171bcd90e96cf138acd072bfa8eb6", "8X8-Q3F", "synthetic 2"),
        Tag(NetworkType.EVM, "0xE37fa506a1C6DE4c5Ae5980C401B2bAc6eDfc89F", "b881c16794bd7be22fb2c6c0e7aa1873f453ea6d0a61983f1c66a64c117d0143", "YH9-YMV", "synthetic 3"),
        Tag(NetworkType.EVM, "0x9858EfFD232B4033E47d90003D41EC34EcaEda94", "432abeb1ae257b3b4b29983746f64d5198dde531bf7361349757b7a53ba7bbd2", "K3E-YAC", "the BIP-39 test phrase \"abandon ... about\""),
        Tag(NetworkType.BITCOIN, "tb1qv4tqscfwjggmuky2dahtl3tk3827s7ltmtywgk", "289d27866c591f810542f6fd6181e91459d368008394e871df1135a43a8f5038", "B79-PG0", "synthetic 1"),
        Tag(NetworkType.BITCOIN, "tb1qfccpfv0haq8q4q9wmgpt8jryrfp2msysllfy9r", "8640f665dde9caa7880a594d0a5eca535f3fa42ae6d443cb80430140aa625d52", "BWZ-T8A", "synthetic 2"),
        Tag(NetworkType.BITCOIN, "tb1qhwuadx7q2mh85adag8csn7hk3enycy4vgzxj7y", "28befdea34a4f67a38a63c4417b6f0fe9441600371346c308542c7ae004b7b81", "JH0-P00", "synthetic 3"),
        Tag(NetworkType.BITCOIN, "tb1q2tjwn50jvju5k7s4pn2ap3kukkf4h8fvd5fu5nwzzm7fhgaatkwsj83dh5", "106e534bb61de6ea3f2860427f6f4fa972ce46b6f01ba1135cf3027d46b3a919", "EB7-4DD", "synthetic 4"),
        Tag(NetworkType.BITCOIN, "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4", "dc705192e4a205d8c403ae7693290df45f09cec04116ad38f6140f349392548f", "BW4-WXG", "BIP-173"),
        Tag(NetworkType.BITCOIN, "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4", "dc705192e4a205d8c403ae7693290df45f09cec04116ad38f6140f349392548f", "BW4-WXG", "BIP-173"),
        Tag(NetworkType.BITCOIN, "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0", "978a18de1368275a68762dd012476e549e76f0dffc5702733e90aea926780e6b", "KSV-F1Q", "BIP-350"),
        Tag(NetworkType.BITCOIN, "bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr", "70867fff851cbf50b71998a3930f344defefeab945e328d7ceebd1524dd9b66c", "XZQ-YNE", "BIP-86"),
        Tag(NetworkType.BITCOIN, "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", "9f63826f3fac8ee5c2bc1c13a0fcdbbe86ceb10769b72dc0fb8f235e67a025d9", "GV7-B21", "the BIP-39 test phrase \"abandon ... about\""),
        Tag(NetworkType.BITCOIN, "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2", "cf0de0cce77a320b741eab392395f5a5708e16beb87a74e60c4fc669b7c4fc85", "E27-1DF", "a common documentation example"),
        Tag(NetworkType.BITCOIN, "3AvqEaTeFHgkZvdVA1Z3eevDafaS1ZxrZS", "efb3e36890b53ccdb8d0c4b4dcb027724728b12c368559f12a4a180faf54f524", "8WM-B2B", "synthetic 1 as P2SH"),
        Tag(NetworkType.BITCOIN, "mpkmc64BWQodFsQfkUrq3wmcJ8tRNVKTzU", "bd86f56ed4fa2e2a34fff6ae07c47895e65af364150a54759a3e27db50957b03", "WSD-F6S", "synthetic 1 as testnet P2PKH"),
        Tag(NetworkType.BITCOIN, "2N2V3JKPfrkC6miG2q9AvGbuUo1nbmAKZ6d", "241530d4b8a6ad89a8a7c4dd235036c123fd3ac7c2b0ee41088488fa78a93b27", "4FY-KNH", "synthetic 1 as testnet P2SH"),
        Tag(NetworkType.BITCOIN, "bcrt1qv4tqscfwjggmuky2dahtl3tk3827s7ltezarll", "db5ba1cac0ee18ff038e19c349cf326b16546be62045c1250e14382ec1753488", "2SA-6QS", "synthetic 1 on regtest"),
        Tag(NetworkType.TRON, "TETj7zdzise1b8xKjQTv9Woq2GRMMkTSqL", "1d2b484ea417848c10b5f5c7bd27d73243e275782fd874603f87f330a14896d6", "8FH-7AY", "synthetic 1"),
        Tag(NetworkType.TRON, "TTfhYRHstPmrwbqJqzhZU4AWc6rFLFdNdR", "8bd0b6f4f8a849506efdf7b259caadf85bbbbb3499e537ca0400287cd03f917e", "BEX-VPD", "synthetic 2"),
        Tag(NetworkType.TRON, "TUEZSdKsoDHQMeZwihtdoBiN46zxhGWYdH", "9e30498453e8fc59262c330734c586adaa9a5fb0420cd7127ba228298edb8ed1", "NAD-5ZC", "the BIP-39 test phrase \"abandon ... about\""),
        Tag(NetworkType.SOLANA, "8C3X7BTyfm6Vde74kxDJmRL47XGW2tsiXQF3kGvYdi11", "ec5733aea2eb126f20d1d0fc40c63415a5b9ae11bc1544484e98f886a2c187cc", "MPW-TW4", "synthetic 1"),
        Tag(NetworkType.SOLANA, "77tbXVQk8UgkHgB8i87FDofrQpF537EGRawH2bC6geKF", "c703875fa7d0d629ec335c4414171ffd5f4b384ccfc20174984aad4718c00f65", "BX5-KGK", "synthetic 2"),
        Tag(NetworkType.SOLANA, "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk", "27a6b1176382517aff40d143c345dc296940ed8b828e0ca951d87b4d96eb602e", "D50-EV2", "the BIP-39 test phrase \"abandon ... about\""),
        Tag(NetworkType.SOLANA, "11111111111111111111111111111111", "d259fe785121636e3b800ac1cea46a3443fa9c41f63e6811d05fba457378d3ab", "8FX-9RG", "the System Program"),
        Tag(NetworkType.SUI, "0x64072793e9b7e386427c1226fa38bca809b409c0aa2216bac53ad2f57377dfd9", "d147738f9c1a748d5a788f1adf6c60b5de994afe6053351b86e10170b4384ecb", "VTC-MNZ", "synthetic 1"),
        Tag(NetworkType.SUI, "0xefc2fae5ec2bcf96f958f521078e1287512daac370841622039640ac821e5fd8", "8b83fe8578c5d1101bec04fa11e9313d84cfd298b374d0b3ba74708bcb78e18f", "GK7-X56", "synthetic 2"),
        Tag(NetworkType.SUI, "0x5e93a736d04fbb25737aa40bee40171ef79f65fae833749e3c089fe7cc2161f1", "4788e0ad660f63f25d28ec68df8ef059530a32120de0a8258472dbfc9a2cb20c", "AC5-344", "the BIP-39 test phrase \"abandon ... about\""),
        Tag(NetworkType.TON, "0QBuqSZrrJN1u_0cTnkg11lh8F79MI-JkajmHCIJL2Xpwd-Y", "b36fe586f8bf9d06a00002294cf3df670d126d787b532665eba97234b5b27f4d", "1M9-6TY", "synthetic 1"),
        Tag(NetworkType.TON, "UQBlQw87Pda_Y0Q--pxVM_IgFhvthz6dFIS9xxWLCzEma3F-", "0ebfa0012313a9eaaef28545b928658c8019650bd7863e532e70a3038b455222", "G0C-PA2", "synthetic 2"),
    )
}
