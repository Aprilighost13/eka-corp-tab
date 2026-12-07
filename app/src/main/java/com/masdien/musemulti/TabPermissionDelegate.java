package com.masdien.musemulti;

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
