package com.masdien.musemulti

/**
 * Daftar slot akun — versi TAB (GeckoView).
 *
 * Di Eka Corp biasa, satu slot = satu proses + satu data
 * directory WebView. Di sini pemisahnya adalah contextId Gecko
 * (identitas kontekstual): satu proses, satu GeckoRuntime, dan
 * tiap slot membuka GeckoSession dengan contextId sendiri,
 * sehingga cookie/storage antar akun tetap terpisah dan awet.
 *
 * Id slot SENGAJA sama persis dengan Eka Corp biasa
 * (acc_dhy, acc_elio, acc_myon, acc_04..acc_15) supaya file
 * cadangan .ekabak bisa dipertukarkan dua arah: akun hasil
 * impor mendarat di slot yang sama.
 */
object AccountRegistry {

    data class Slot(
        val id: String,
        val defaultName: String,
    )

    val slots = listOf(
        Slot("acc_dhy", "Dhy"),
        Slot("acc_elio", "Elio"),
        Slot("acc_myon", "Myon"),
        Slot("acc_04", "Akun 4"),
        Slot("acc_05", "Akun 5"),
        Slot("acc_06", "Akun 6"),
        Slot("acc_07", "Akun 7"),
        Slot("acc_08", "Akun 8"),
        Slot("acc_09", "Akun 9"),
        Slot("acc_10", "Akun 10"),
        Slot("acc_11", "Akun 11"),
        Slot("acc_12", "Akun 12"),
        Slot("acc_13", "Akun 13"),
        Slot("acc_14", "Akun 14"),
        Slot("acc_15", "Akun 15"),
    )

    fun slotById(id: String): Slot? = slots.firstOrNull { it.id == id }

    /** contextId Gecko untuk slot ini — kunci isolasi cookie. */
    fun contextId(slotId: String): String = "ekacorp_$slotId"
}
