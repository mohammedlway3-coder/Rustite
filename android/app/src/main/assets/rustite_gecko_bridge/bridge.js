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

    const sendResult = (value) => {
      let encoded;
      try {
        encoded = JSON.stringify(value);
      } catch (_) {
        encoded = "null";
      }
      port.postMessage({
        type: "evaluate-result",
        id: message.id,
        result: typeof encoded === "string" ? encoded : "null"
      });
    };
    try {
      // Gecko content scripts have an isolated JS scope but operate on the
      // document DOM, which is exactly what Rustite's page tools require.
      const result = Function('"use strict"; return (' + message.code + ');')();
      // Support Promise-returning page diagnostics and browser APIs as well as
      // the synchronous snippets used by existing page tools.
      Promise.resolve(result).then(sendResult, (error) => {
        port.postMessage({
          type: "evaluate-result",
          id: message.id,
          error: String(error && error.message ? error.message : error)
        });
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
