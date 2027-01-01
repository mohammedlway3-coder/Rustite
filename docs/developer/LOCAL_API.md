# Rustite Local API

## HTML extensions

Installed HTML extensions run in Rustite's private WebView host. External navigation and resources are blocked. A main-frame, origin-scoped AndroidX WebKit message listener exposes `window.Rustite.request(service, params)`. HTML extensions currently have the `component.list` service, with a first-use approval dialog and a short-lived token scoped to the current launch.

```js
const result = await window.Rustite.request("component.list");
console.log(result.components);
```

## Android companion IPC

Rustite exports `dev.rustite.action.LOCAL_API` behind signature permission `dev.rustite.permission.LOCAL_API`. Binder dispatch uses `Binder.getCallingUid()`, requires exactly one package for the UID, verifies that package's signing certificate against Rustite's installed signing certificate, and maps the package to a fixed component ID. Client-provided component IDs are ignored.

The shared companion SDK is wired into all five companion apps. Each app includes controls to list installed Rustite components and request opening an HTTP/HTTPS URL in a regular Rustite tab. Each capability requires a separate explicit approval and receives a short-lived component-scoped token.

```kotlin
val result = RustiteLocalApiClient(context).request(
    "browser.open",
    JSONObject().put("url", "https://example.com").put("destination", "tab")
)
```

The first request for a capability can return `approval_required`. Approve it in Rustite, then retry from the companion app. The `component.list` host service reports installed companion packages and installed HTML extensions.

## Security boundaries

- The Binder caller UID and package signing certificate are verified by Rustite.
- Companion package IDs are fixed in Rustite's trusted registry.
- The signature-level Android permission requires the shared protected signing identity.
- Capabilities are separately approved and held in memory with bounded expiry.
- HTML extensions run from Rustite's private storage and the bridge is restricted to their verified local origin and main frame.
- No public localhost listener, cookies, credentials, authenticator secrets, or unrestricted filesystem access are exposed.

## Implementation status

Implemented and wired: protocol validation, broker, host-service registry, caller identity verifier, Rustite-only HTML host and bridge, HTML `component.list`, authenticated companion Binder endpoint, per-capability companion approval, companion SDK, installed-component listing, and companion `browser.open`.

Still not enabled: companion file sharing, device data APIs, and production component-to-component service registrations. The signed APK build and Marketplace publication workflows are now automated, but their current runs and publication pull requests must complete review before the ecosystem can be called fully released. End-to-end Binder approval and navigation behavior still need device testing.


## Useful component actions

The host API exposes component-specific operations rather than requiring extensions and companion apps to use a generic component search:

- `device.info.read`: read Rustite's host-device model and Android version.
- `network.status.read`: read the host device's connection type, validated-internet state, and metered state.
- `clipboard.write`: place text deliberately submitted by a component on the Android clipboard. The component must ask for this capability, and its own UI should make the action explicit.
- `file.share`: open Android's share sheet for a user-selected `content://` URI. The companion must grant Rustite temporary read access to that URI first.
- `browser.open`: open a validated HTTP(S) URL in a regular Rustite tab or Void.
- `component.list`: discover installed Rustite components.

Each operation is separately capability-gated. A grant does not authorize other services. File contents are not read by the broker, clipboard contents are never read, and the network API does not inspect traffic or destinations.

## Rolling companion authentication

Companion requests now use unique per-installation P-256 signing keys, not a shared API secret:

- Each companion generates a P-256 key pair in Android Keystore. Its private key is non-exportable and remains on that installation.
- During explicit Rustite approval, the companion's public key is registered against the verified Binder UID/package and fixed component ID.
- Each request signs the protocol, component ID, request ID, service, serialized parameters, and current two-second time-slot counter using ECDSA with SHA-256.
- Rustite checks the registered public key, verifies the signature, accepts only the current or immediately adjacent two-second slot, and rejects reused request IDs.
- Replay identifiers are retained in a bounded, time-limited local cache across Rustite process restarts.
- A changed key requires explicit approval again. The existing capability grant and Binder identity checks remain in force.

The two-second slot is a freshness window, not an obscurity mechanism. It does not hide traffic metadata or make an endpoint untrackable. The underlying private key does not rotate every two seconds; the request signature does. A shared identical secret across companions is deliberately not used.

The signing proof is an additional layer, not a replacement for Android's signature-level permission, Binder UID verification, package/certificate checks, per-capability user approval, or short-lived capability grants.


## Sentinel companion ping

The five first-party Android companions include a small Local API-independent Sentinel responder. Sentinel checks the installed package signer against Rustite, sends an explicit ordered broadcast protected by the signature-level Local API permission, and includes a fresh random challenge. The companion response must echo the exact nonce and expected package/component identity with the supported protocol marker. Only a valid response permits Sentinel's follow-up Android package checks. Missing, unresponsive, mismatched, or malformed responses are reported and skipped, never counted as clean. This is a liveness and identity check, not proof that the module is harmless.
