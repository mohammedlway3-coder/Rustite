# Rustite Local API

## HTML extensions
Installed HTML extensions run in Rustite's private WebView host. External navigation and resources are blocked. A main-frame, origin-scoped AndroidX WebKit message listener exposes `window.Rustite.request(service, params)`. The currently enabled service is `component.list`; first use displays an approval dialog and grants a short-lived token for the current launch.

```js
const result = await window.Rustite.request("component.list");
console.log(result.components);
```

## Android companion IPC
Rustite exports `dev.rustite.action.LOCAL_API` behind signature permission `dev.rustite.permission.LOCAL_API`. Binder dispatch uses `Binder.getCallingUid()`, requires exactly one package for the UID, verifies that package's signing certificate against Rustite's installed signing certificate, and maps the package to a fixed component ID. Client-provided component IDs are ignored.

The first request opens an approval Activity. Only `component.list` is currently enabled. Grants are in-memory, component-scoped, capability-scoped and short-lived. A companion retries after approval.

The five known package names are allowlisted in source, but signed Marketplace component manifests and APK publication still need to be completed. Companion APKs must use the protected shared signing key to pass signature permission and certificate checks.

## Status and boundaries
Implemented: protocol validation, broker, host registry, caller identity verifier, Rustite-only HTML bridge, approval for HTML `component.list`, Binder endpoint and companion approval flow.

Not yet enabled: browser navigation, file sharing, device data, component-to-component calls, signed Marketplace package records, and companion SDK integration in the five APKs. No public localhost listener, cookies, credentials, authenticator secrets, or unrestricted filesystem access are exposed.
