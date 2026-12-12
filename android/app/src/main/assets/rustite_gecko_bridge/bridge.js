/* Rustite's bundled GeckoView content-script bridge.
 * Messages are scoped to the GeckoSession's native port. No page-controlled
 * URL or message can invoke native app actions through this bridge.
 */
(() => {
  "use strict";

  let port;
  try {
    port = browser.runtime.connectNative("rustite");
  } catch (_) {
    return;
  }

  port.onMessage.addListener((message) => {
    if (!message || message.type !== "evaluate" || typeof message.id !== "string" ||
        typeof message.code !== "string" || message.code.length > 65536) {
      return;
    }

    let result;
    try {
      // Gecko content scripts have an isolated JS scope but operate on the
      // document DOM, which is exactly what Rustite's page tools require.
      result = Function('"use strict"; return (' + message.code + ');')();
      let encoded;
      try {
        encoded = JSON.stringify(result);
      } catch (_) {
        encoded = "null";
      }
      port.postMessage({
        type: "evaluate-result",
        id: message.id,
        result: typeof encoded === "string" ? encoded : "null"
      });
    } catch (error) {
      port.postMessage({
        type: "evaluate-result",
        id: message.id,
        error: String(error && error.message ? error.message : error)
      });
    }
  });
})();
