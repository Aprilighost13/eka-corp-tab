package com.masdien.musemulti;

import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoSession;

/**
 * PermissionDelegate GeckoView ditulis di Java (seperti
 * TabNavDelegate) karena override onAndroidPermissionsRequest
 * dari Kotlin gagal dicocokkan terhadap tanda tangan Java-nya
 * di perkakas proyek ini.
 *
 * Logika izin Android-nya sendiri tinggal di TabSessionActivity
 * (Host): delegate ini hanya meneruskan panggilan.
 */
public class TabPermissionDelegate implements GeckoSession.PermissionDelegate {

    public interface Host {
        /** Gecko meminta izin Android (mic/kamera/lokasi). */
        void onAndroidPermissions(String[] permissions, Callback callback);

        /** Halaman meminta mikrofon/kamera (sumber sudah dipilih). */
        void onMediaSources(MediaSource audioSource, MediaSource videoSource,
                            MediaCallback callback);
    }

    private final Host host;

    public TabPermissionDelegate(Host host) {
        this.host = host;
    }

    @Override
    public void onAndroidPermissionsRequest(GeckoSession session,
                                            String[] permissions,
                                            Callback callback) {
        host.onAndroidPermissions(permissions, callback);
    }

    /**
     * Izin konten (izin situs di luar mic/kamera): autoplay
     * bersuara, akses storage lintas origin, EME/Widevine,
     * notifikasi web, penyimpanan persisten. Bawaan GeckoView
     * bila tidak ditangani adalah VALUE_PROMPT yang tidak
     * pernah dijawab siapa pun di aplikasi tertanam — bagi
     * halaman itu sama saja ditolak diam-diam, dan fitur
     * muse.ai yang membutuhkannya (audio panggilan, iframe
     * Meta) gagal tanpa pesan apa pun. Firefox menjawab ini
     * lewat kebijakan izin situsnya; di sini jenis yang aman
     * untuk situs yang sedang dibuka user DIBERIKAN, sisanya
     * (geolokasi, XR, tracking) ditolak.
     */
    @Override
    public GeckoResult<Integer> onContentPermissionRequest(
            GeckoSession session, ContentPermission permission) {
        int value;
        switch (permission.permission) {
            case GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE:
            case GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE:
            case GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS:
            case GeckoSession.PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS:
            case GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE:
            case GeckoSession.PermissionDelegate.PERMISSION_DESKTOP_NOTIFICATION:
                value = ContentPermission.VALUE_ALLOW;
                break;
            default:
                value = ContentPermission.VALUE_DENY;
                break;
        }
        return GeckoResult.fromValue(value);
    }

    @Override
    public void onMediaPermissionRequest(
            GeckoSession session,
            String uri,
            MediaSource[] video,
            MediaSource[] audio,
            MediaCallback callback) {
        MediaSource videoSource = null;
        if (video != null) {
            for (MediaSource source : video) {
                if (source.source == MediaSource.SOURCE_CAMERA) {
                    videoSource = source;
                    break;
                }
            }
            if (videoSource == null && video.length > 0) {
                videoSource = video[0];
            }
        }
        MediaSource audioSource = null;
        if (audio != null && audio.length > 0) {
            audioSource = audio[0];
        }
        host.onMediaSources(audioSource, videoSource, callback);
    }
}
