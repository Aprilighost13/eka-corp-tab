// Eka Bridge — content script (v0.2).
//
// Dua tugas:
//  1. Menyapa background supaya store cookie partisi sesi ini
//     ditemukan (untuk ekspor).
//  2. IMPOR: bila background membalas sapaan dengan header
//     cookie untuk domain halaman ini (impor sedang
//     dipersenjatai aplikasi), tanam cookie-nya lewat
//     document.cookie — cookie mendarat di partisi contextId
//     tab ini secara pasti, tanpa menebak store — lalu lapor
//     selesai. Cookie httpOnly kehilangan sifat httpOnly-nya
//     lewat jalur ini, tapi tetap sah untuk login.
(function () {
  function setCookies(header) {
    var expiry = new Date(Date.now() + 180 * 24 * 3600 * 1000).toUTCString();
    header.split(";").forEach(function (pair) {
      var t = pair.trim();
      if (!t) return;
      try {
        document.cookie =
          t + "; path=/; expires=" + expiry + "; Secure; SameSite=None";
      } catch (e) {}
    });
    try {
      browser.runtime
        .sendMessage({ type: "eka-import-done", domain: location.hostname })
        .catch(function () {});
    } catch (e) {}
  }

  function hello() {
    try {
      browser.runtime
        .sendMessage({ type: "eka-hello", url: location.href })
        .then(function (resp) {
          if (resp && resp.type === "set-cookies" && resp.header) {
            setCookies(resp.header);
          }
        })
        .catch(function () {});
    } catch (e) {}
  }

  hello();
  window.addEventListener("pageshow", hello);
  setTimeout(hello, 1500);
})();
