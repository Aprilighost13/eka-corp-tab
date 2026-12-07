package com.masdien.musemulti;

import org.mozilla.geckoview.GeckoSession;

import java.util.List;

/**
 * NavigationDelegate Gecko ditulis di Java: tanda tangan
 * onLocationChange di GeckoView 128 (List + Boolean kotak)
 * tidak cocok dengan pemetaan tipe Kotlin, jadi jembatan kecil
 * ini meneruskannya ke callback Kotlin.
 */
public class TabNavDelegate implements GeckoSession.NavigationDelegate {

    public interface Callback {
        void onLocation(String url);

        void onCanGoBackChanged(boolean canGoBack);
    }

    private final Callback callback;

    public TabNavDelegate(Callback callback) {
        this.callback = callback;
    }

    @Override
    public void onLocationChange(
            GeckoSession session,
            String url,
            List<GeckoSession.PermissionDelegate.ContentPermission> perms,
            Boolean hasUserGesture) {
        callback.onLocation(url);
    }

    @Override
    public void onCanGoBack(GeckoSession session, boolean canGoBack) {
        callback.onCanGoBackChanged(canGoBack);
    }
}
