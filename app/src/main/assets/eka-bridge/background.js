// Eka Bridge — background script (v0.2).
//
// Aplikasi (Kotlin, GeckoTab) berbicara lewat port native
// ("browser"):
//  - {type:"arm-import", cookies:{domain: header}}: simpan;
//    sapaan content script dari domain yang cocok dijawab
//    {type:"set-cookies", header} supaya content script
//    menanam cookie di partisi tab-nya sendiri. Laporan
//    "eka-import-done" dari content script diteruskan ke
//    aplikasi sebagai {type:"domain-done", domain}.
//  - {type:"disarm-import"}: cabut persenjataan.
//  - {type:"export", storeId, domains}: baca cookie (termasuk
//    httpOnly) dari store partisi sesi untuk ekspor .ekabak.
// Store partisi ditemukan dari sapaan content script: store
// yang tabIds-nya memuat tab pengirim (atau satu-satunya store
// non-bawaan yang sedang punya tab hidup).
let nativePort = null;
let armedImport = null;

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
    const active = stores.filter(
      (s) => s.id !== "firefox-default" && s.tabIds && s.tabIds.length > 0
    );
    if (active.length >= 1) return active[0].id;
  } catch (e) {}
  return null;
}

browser.runtime.onMessage.addListener(async function (msg, sender) {
  if (!msg) return null;
  if (msg.type === "eka-hello") {
    const storeId = await findStoreId(sender);
    if (storeId) {
      const port = ensurePort();
      if (port) {
        try {
          port.postMessage({ type: "store", storeId: storeId, url: msg.url || "" });
        } catch (e) {}
      }
    }
    if (armedImport && msg.url) {
      try {
        const host = new URL(msg.url).hostname;
        const header = armedImport[host];
        if (header) return { type: "set-cookies", header: header };
      } catch (e) {}
    }
    return null;
  }
  if (msg.type === "eka-import-done") {
    const port = ensurePort();
    if (port) {
      try {
        port.postMessage({ type: "domain-done", domain: msg.domain });
      } catch (e) {}
    }
  }
  return null;
});

async function onNativeMessage(msg) {
  if (!msg) return;
  if (msg.type === "arm-import") {
    armedImport = msg.cookies || {};
  } else if (msg.type === "disarm-import") {
    armedImport = null;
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
