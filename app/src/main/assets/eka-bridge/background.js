// Eka Bridge — background script.
//
// Aplikasi (Kotlin, GeckoTab) berbicara lewat port native
// ("browser"). Alur:
//  1. Content script menyapa -> background mencari store cookie
//     yang memuat tab pengirim (store dengan tabIds terisi =
//     partisi sesi yang sedang terbuka) -> lapor {type:"store"}
//     ke aplikasi.
//  2. Aplikasi mengirim {type:"import", storeId, cookies:[...]}
//     -> browser.cookies.set satu per satu ke store itu ->
//     balas {type:"import-done", reqId, errors}.
//  3. Aplikasi mengirim {type:"export", storeId, domains:[...]}
//     -> browser.cookies.getAll per domain (termasuk cookie
//     httpOnly, yang tidak bisa dibaca JavaScript halaman) ->
//     balas {type:"export-result", reqId, cookies:{domain: "..."}}.
let nativePort = null;

function ensurePort() {
  if (nativePort) return nativePort;
  try {
    nativePort = browser.runtime.connectNative("browser");
    nativePort.onMessage.addListener(onNativeMessage);
    nativePort.onDisconnect.addListener(function () {
      nativePort = null;
    });
  } catch (e) {
    nativePort = null;
  }
  return nativePort;
}

async function findStoreId(sender) {
  try {
    const stores = await browser.cookies.getAllCookieStores();
    const tabId = sender && sender.tab ? sender.tab.id : null;
    if (tabId != null) {
      for (const s of stores) {
        if (s.tabIds && s.tabIds.indexOf(tabId) >= 0) return s.id;
      }
    }
    // Cadangan: satu-satunya store non-bawaan yang sedang punya
    // tab hidup — di aplikasi ini hanya ada satu sesi di layar.
    const active = stores.filter(
      (s) => s.id !== "firefox-default" && s.tabIds && s.tabIds.length > 0
    );
    if (active.length === 1) return active[0].id;
    if (active.length > 1) return active[0].id;
  } catch (e) {}
  return null;
}

browser.runtime.onMessage.addListener(async function (msg, sender) {
  if (!msg || msg.type !== "eka-hello") return;
  const storeId = await findStoreId(sender);
  if (storeId) {
    const port = ensurePort();
    if (port) {
      try {
        port.postMessage({ type: "store", storeId: storeId, url: msg.url || "" });
      } catch (e) {}
    }
  }
});

async function onNativeMessage(msg) {
  if (!msg) return;
  if (msg.type === "import") {
    let errors = 0;
    for (const c of msg.cookies || []) {
      try {
        await browser.cookies.set({
          url: c.url,
          name: c.name,
          value: c.value,
          path: "/",
          secure: true,
          storeId: msg.storeId,
          expirationDate: c.expirationDate,
        });
      } catch (e) {
        errors++;
      }
    }
    if (nativePort) {
      nativePort.postMessage({
        type: "import-done",
        reqId: msg.reqId,
        errors: errors,
      });
    }
  } else if (msg.type === "export") {
    const out = {};
    for (const d of msg.domains || []) {
      try {
        const cs = await browser.cookies.getAll({
          domain: d,
          storeId: msg.storeId,
        });
        out[d] = cs.map((c) => c.name + "=" + c.value).join("; ");
      } catch (e) {
        out[d] = "";
      }
    }
    if (nativePort) {
      nativePort.postMessage({
        type: "export-result",
        reqId: msg.reqId,
        cookies: out,
      });
    }
  }
}

ensurePort();
