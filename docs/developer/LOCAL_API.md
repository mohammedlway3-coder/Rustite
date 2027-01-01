# Rustite Local API

Status: **design and developer contract**. This document describes the intended local integration surface. An API described here is not available until a Rustite release explicitly lists it as implemented.

## Goals

The Local API lets Rustite, approved HTML extensions, and separately installed companion apps exchange narrowly scoped requests on one Android device. It is not a public internet API, and it is not a general-purpose localhost server.

## Trust model

- Rustite is the policy authority and owns the component registry and grants.
- Every component has a stable ID and a declared set of capabilities.
- A component receives only short-lived, revocable grants for capabilities the user approved.
- Requests are validated by Rustite. Components never receive another component's private storage or credentials.
- Component-to-component calls are routed through Rustite, not direct unrestricted app-to-app sockets.
- Authenticator seeds, passwords, Firebase credentials, browser cookies, and private account data are never exposed through the general component API.
- A timeout, malformed request, unknown component, missing grant, or expired token fails closed.

## Transport

The intended Android transport is a Rustite-owned loopback broker bound only to `127.0.0.1` on an ephemeral port. The port is not a security boundary. Each client must also present a high-entropy, short-lived bearer token issued for that component and grant.

The broker must:
- reject non-loopback peers;
- use bounded request bodies, strict JSON parsing, request timeouts, and rate limits;
- avoid logging bearer tokens or request payloads that may contain user data;
- rotate tokens when grants change and revoke them when a component is disabled;
- never enable cleartext access on a non-loopback interface;
- require user confirmation for actions with external effects, such as opening a URL or sharing a file.

A static port, shared ecosystem-wide token, or exported unauthenticated HTTP endpoint is explicitly prohibited.

## Request envelope

Requests use JSON and include a protocol version and request ID:

```json
{
  "protocol": "rustite.local.v1",
  "requestId": "client-generated-id",
  "service": "browser.open",
  "params": {
    "url": "https://example.org",
    "destination": "void"
  }
}
```

Success:

```json
{
  "protocol": "rustite.local.v1",
  "requestId": "client-generated-id",
  "ok": true,
  "result": {
    "accepted": true
  }
}
```

Failure:

```json
{
  "protocol": "rustite.local.v1",
  "requestId": "client-generated-id",
  "ok": false,
  "error": {
    "code": "permission_denied",
    "message": "The component has not been granted browser.open."
  }
}
```

## Initial service registry

| Service | Capability | Purpose |
| --- | --- | --- |
| `browser.open` | `browser.open` | Ask Rustite to open a validated HTTP(S) URL in a regular tab or Void |
| `browser.context.read` | `browser.context.read` | Read a deliberately limited current-page summary, never cookies or credentials |
| `component.list` | `component.list` | List public service declarations for enabled components |
| `component.call` | `component.call` | Ask Rustite to route a declared service call to another enabled component |
| `file.share` | `file.share` | Exchange a user-selected content URI with temporary read permission |
| `device.info.read` | `device.info.read` | Read an allowlisted, non-sensitive device summary |

Service calls must validate the target component's manifest declaration and the caller's grant. The target component must separately approve or declare the service it provides.

## HTML extension bridge

HTML extensions should use a narrow promise-based bridge, not raw socket access:

```javascript
const result = await window.Rustite.request({
  service: "browser.open",
  params: {
    url: "https://example.org",
    destination: "void"
  }
});
```

The bridge is injected only into content Rustite has loaded as a verified extension. It must not be injected into arbitrary websites, regular browsing pages, or third-party iframes. The host must validate the extension origin and capability on every call.

If the bridge is absent, an extension should display a clear compatibility message rather than silently falling back to an unauthenticated local endpoint.

## Android companion apps

A companion app must declare its component ID, protocol version, and provided/required services in its signed Marketplace manifest. Rustite must explicitly register and grant the component before it can make broker requests. Android package identity and signing-certificate identity must be checked against the verified manifest.

The Android caller-identity verification primitive is implemented, but no exported Binder transport invokes it yet. The in-memory session primitive is also not connected to a transport or user-approval screen. The expected package name and certificate digest must be taken from Rustite's verified Marketplace manifest, never from caller-supplied fields. Third-party developers must not guess a port, scrape Rustite private preferences, or attempt to bypass the broker.

## Example: browser open

Illustrative HTTP exchange after Rustite has issued a session endpoint and token:

```http
POST /v1/request HTTP/1.1
Host: 127.0.0.1:<ephemeral-port>
Authorization: Bearer <component-scoped-short-lived-token>
Content-Type: application/json

{
  "protocol": "rustite.local.v1",
  "requestId": "demo-001",
  "service": "browser.open",
  "params": {
    "url": "https://example.org",
    "destination": "void"
  }
}
```

This example is a protocol illustration, not a claim that the endpoint is already shipped.

## Implementation status

- [x] Protocol envelope and trust-boundary contract documented.
- [x] Shared strict request/response validator added in `RustiteLocalApiProtocol.kt`.
- [x] Component-scoped, high-entropy, short-lived in-memory grant sessions added in `RustiteLocalApiSessions.kt`.
- [x] Unit tests added for capability isolation, component isolation, expiry, revocation, and invalid grants.
- [x] In-process component service registry and capability-checked request router added in `RustiteLocalApiBroker.kt`.
- [x] Rustite-owned host service registration added, separating browser/device/file host operations from component-provided services.
- [x] Component-to-component routing checks caller grants and target-declared services; Rustite host services use a separate allowlisted handler registry. Broker tests cover routing, denial, unregister/revocation, invalid declarations, and host-service dispatch.
- [x] Initial capability/service names documented.
- [ ] Android loopback broker and lifecycle.
- [ ] User-facing component registration and approval flow. The session primitive exists, but no production caller is currently allowed to issue grants.
- [ ] HTML extension runtime and restricted JavaScript bridge.
- [x] Android caller identity verifier added: it checks the Binder UID-to-package mapping and the installed package signing-certificate SHA-256 against an expected Marketplace identity. The Binder transport, verified-manifest lookup, user approval, and companion SDK are still pending.
- [ ] Component-to-component routing.
- [ ] Integration tests and Marketplace manifest validation.

Do not publish a component as Local API-compatible until its relevant checklist items are implemented and tested in a Rustite release.


### Broker core (implemented)

`RustiteLocalApiBroker` is the in-process routing layer. Rustite registers
handlers against a verified component ID and the services that component
declares. A caller must present a live session token with the capability
required by the requested service. For `component.call`, the broker also
checks that the target component is registered and that the target declared
the requested service. The target handler receives the caller component ID,
not an anonymous request.

Unregistering a component removes its service registrations and revokes all
sessions issued to that component. The broker does not itself establish Android
caller identity or display consent UI. Those are mandatory prerequisites for
the future exported IPC transport; until that work is complete, the broker is
an in-process foundation and is not a third-party app endpoint.
