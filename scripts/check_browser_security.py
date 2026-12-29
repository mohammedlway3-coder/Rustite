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
assert 'scheme == "http" || scheme == "https"' in engine, "Gecko navigation must keep its explicit web-scheme allowlist"
assert 'setOf("mailto", "tel", "sms", "geo")' in main, "External protocol allowlist changed; review before widening"

assert "showMarketplaceTermsDialog()" in store and 'setNeutralButton("View TOS", null)' in store, "Marketplace must show the TOS notice and full terms"
assert 'setNegativeButton("No thanks")' in store and 'setPositiveButton("Acknowledge")' in store, "Marketplace TOS choices are missing"
assert '"marketplaceTosAcknowledged" to true' in store, "Marketplace acknowledgement must be persisted to the account"
assert "runTransaction" in store, "Marketplace acknowledgement must only be created once"
assert "SetOptions.merge()" in main, "Cloud sync must preserve the separate Marketplace acknowledgement field"
assert "allow delete: if false;" in firestore_rules, "Account document deletion must not erase the permanent acknowledgement"
assert "request.resource.data.get('marketplaceTosAcknowledged', false)" in firestore_rules and "== resource.data.marketplaceTosAcknowledged" in firestore_rules, "Firestore must prevent changing an existing acknowledgement"
assert "marketplaceTosAcknowledged" in firestore_rules, "Firestore rules must protect the acknowledgement fields"

print("Rustite browser security baseline checks passed.")
