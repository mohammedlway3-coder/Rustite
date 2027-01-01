# Rustite Local API

Rustite Local API is a permission-gated interface for first-party and third-party components.

## HTML extension bridge

Installed HTML extensions run only in Rustite's private WebView host. The host blocks external navigation and remote resources. Rustite injects a promise-based `window.Rustite.request(service, params)` API into the extension's main frame through AndroidX WebKit's origin-scoped message listener.

Current HTML bridge service:

- `component.list`: returns component IDs registered with Rustite's in-process broker.

The first request displays a Rustite permission prompt. The user can allow the capability for the current launch or deny it. The short-lived token is revoked when the extension activity closes. Other services are denied until their host handlers and permission flows are implemented.

Example:

```js
const result = await window.Rustite.request("component.list");
console.log(result.components);
```

The bridge accepts only the extension's own HTTPS asset origin and main frame. It does not expose Android objects, file paths, cookies, Firebase credentials, or arbitrary network access.

## Android companion transport

Android companion IPC remains a separate implementation milestone. Rustite has a Binder caller identity verifier primitive, but does not yet expose a production companion service or publish verified component package/certificate identities. Companion APKs must not claim Local API access until the signed Marketplace manifest, package/certificate binding, explicit user approval, and Binder transport are all connected.

## Security model

- Component IDs and package identities come from verified Marketplace metadata, never from caller-supplied claims.
- Grants are component-scoped, capability-scoped, in-memory, and short-lived.
- Components cannot register executable handlers directly. Rustite owns service registration.
- Component-to-component routing must enforce caller and target grants independently.
- No unauthenticated localhost listener is used.
- No credentials, authenticator secrets, cookies, or unrestricted filesystem access are exposed.

## Status

Implemented: protocol validation, in-memory grants, broker core, host service registry, Android caller identity verification, Rustite-only HTML installation host, origin-scoped main-frame bridge, and one-launch user consent for `component.list`.

Not yet implemented: external Android Binder transport, signed companion package identities in the Marketplace, companion SDK integration, production browser/file/device host handlers, and full component-to-component consent routing.
