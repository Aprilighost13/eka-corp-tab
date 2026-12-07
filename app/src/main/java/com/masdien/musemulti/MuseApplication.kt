package com.masdien.musemulti

import android.app.Application

/**
 * Versi TAB: tidak ada lagi trik data-directory WebView.
 * GeckoRuntime dibuat malas (lazy) oleh GeckoTab saat sesi
 * pertama dibuka — proses dashboard tidak menyentuh mesin
 * browser sama sekali.
 */
class MuseApplication : Application()
