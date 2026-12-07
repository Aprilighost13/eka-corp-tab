// Eka Bridge — content script. Tugasnya cuma menyapa background
// script supaya background tahu ada tab sesi yang hidup, lalu
// background mencari "store" cookie milik tab ini (partisi
// contextId akun yang sedang dibuka) dan melaporkannya ke
// aplikasi lewat port native.
(function () {
  function hello() {
    try {
      browser.runtime
        .sendMessage({ type: "eka-hello", url: location.href })
        .catch(function () {});
    } catch (e) {}
  }
  hello();
  window.addEventListener("pageshow", hello);
  setTimeout(hello, 1500);
})();
