#!/usr/bin/env python3
"""Static regression checks for Rustite's browser security baseline."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


manifest = read("android/app/src/main/AndroidManifest.xml")
extension = read("android/app/src/main/assets/rustite_gecko_bridge/manifest.json")
main = read("android/app/src/main/java/dev/rustite/MainActivity.kt")
engine = read("android/app/src/main/java/dev/rustite/GeckoBrowserEngine.kt")
store = read("android/app/src/main/java/dev/rustite/ComponentStoreActivity.kt")
sentinel = read("android/app/src/main/java/dev/rustite/RustiteSentinelActivity.kt")
qr_detector = read("android/app/src/main/java/dev/rustite/RustiteQrPageDetector.kt")
firestore_rules = read("firestore.rules")

assert 'android:usesCleartextTraffic="false"' in manifest, "App-wide cleartext traffic must stay disabled"
assert '"<all_urls>"' not in extension, "Gecko extension must not request unrestricted all-URL host access"
assert '"http://*/*"' in extension and '"https://*/*"' in extension, "Extension web host scope is incomplete"
assert "MIXED_CONTENT_NEVER_ALLOW" in main, "Mini WebView must block mixed content"
assert "settings.safeBrowsingEnabled = true" in main, "Mini WebView Safe Browsing must stay enabled"
assert "setAcceptThirdPartyCookies(this, false)" in main, "Mini WebView must block third-party cookies"
assert "settings.allowFileAccess = false" in main and "settings.allowContentAccess = false" in main, "Mini WebView local file/content access must stay disabled"
void = read("android/app/src/main/java/dev/rustite/VoidActivity.kt")
assert "settings.allowFileAccess = false" in void and "settings.allowContentAccess = false" in void, "Void WebView local file/content access must stay disabled"
assert "settings.allowUniversalAccessFromFileURLs = false" in void, "Void WebView universal file URL access must stay disabled"
assert "handler?.cancel()" in void and "handler?.proceed()" not in void, "Void WebView must cancel TLS certificate errors"
assert "Allow website access?" in void and "request.origin" in void, "Void WebView permissions must require per-origin consent"
assert "if (!isUserGesture) return false" in void, "Void WebView popups must require a user gesture"
assert "onReceivedSslError" in void, "Void WebView must explicitly handle TLS errors"
assert 'scheme == "http" || scheme == "https"' in engine, "Gecko navigation must keep its explicit web-scheme allowlist"
assert 'setOf("mailto", "tel", "sms", "geo")' in main, "External protocol allowlist changed; review before widening"

assert "showMarketplaceTermsDialog()" in store and 'setNeutralButton("View TOS", null)' in store, "Marketplace must show the TOS notice and full terms"
assert 'setNegativeButton("No thanks")' in store and 'setPositiveButton("Acknowledge")' in store, "Marketplace TOS choices are missing"
assert '"marketplaceTosAcknowledged" to true' in store, "Marketplace acknowledgement must be persisted to the account"
assert "runTransaction" in store, "Marketplace acknowledgement must only be created once"
assert "SetOptions.merge()" in main, "Cloud sync must preserve the separate Marketplace acknowledgement field"
assert "allow delete: if isOwner();" in firestore_rules, "Verified owners must retain the account deletion path"
assert "function hasCurrentMarketplaceAcknowledgement(data)" in firestore_rules, "Firestore must validate the current acknowledgement version"
assert "function isValidNewMarketplaceAcknowledgement()" in firestore_rules, "Firestore must validate new acknowledgement writes"
assert "request.resource.data.get('marketplaceTosAcknowledgedAt', null) == request.time" in firestore_rules, "Acknowledgement time must be server-generated"
assert "hasCurrentMarketplaceAcknowledgement(resource.data)" in firestore_rules and "acknowledgementFieldsUnchanged()" in firestore_rules, "Firestore must prevent changing an existing current acknowledgement"

assert 'android:name=".RustiteSentinelActivity"' in manifest, "Sentinel Security Centre must be registered"
assert "RustiteSentinelActivity" in main, "Browser menu must expose Sentinel"
assert "RustiteSentinelActivity" in read("android/app/src/main/java/dev/rustite/VoidActivity.kt"), "Void menu must expose Sentinel"
assert "FLAG_DEBUGGABLE" in sentinel and "FLAG_ALLOW_BACKUP" in sentinel, "Sentinel package-flag checks are missing"
assert "FLAG_USES_CLEARTEXT_TRAFFIC" in sentinel, "Sentinel cleartext-policy check is missing"
assert "RustiteAuthenticatorVault" in sentinel, "Sentinel must check local vault readability"
assert "not yet inventory" in sentinel and "not included in this first Sentinel scan" in sentinel, "Sentinel limitations must be explicit"
assert "uninstall" not in sentinel.lower() and "delete(" not in sentinel.lower(), "Initial Sentinel scan must remain read-only"

assert "rasterizeInlineSvg" in qr_detector and "image/svg+xml" in qr_detector, "Inline SVG QR decoding is missing"
assert "document.querySelectorAll('img,canvas,svg')" in qr_detector, "QR scan must inspect image, canvas and inline SVG elements"
assert ".slice(0,24)" not in qr_detector, "QR scan must not truncate candidates before visibility checks"
assert "ALSO_INVERTED" in qr_detector, "QR scan should support inverted QR designs"
assert "listOf(900L, 1900L, 3400L)" in main, "Browser QR scan retry schedule is missing"

sanitizer = read("android/app/src/main/java/dev/rustite/RustiteLogSanitizer.kt")
assert "sanitizeUrl" in sanitizer, "URL log sanitizer is missing"
assert "RustiteLogSanitizer.sanitizeUrl(url)" in main, "Gecko URL log entries must be sanitized"
assert "signature.size != 64" in read("android/app/src/main/java/dev/rustite/RustiteUpdateManifestVerifier.kt"), "Ed25519 signatures must be exactly 64 bytes"

print("Rustite browser security baseline checks passed.")
