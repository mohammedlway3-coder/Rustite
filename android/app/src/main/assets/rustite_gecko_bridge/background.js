/* Rustite's local GeckoView request filter.
 * Rules are bundled with the app; reports stay in browser.storage.local.
 * The report deliberately stores hostnames and resource types only, never
 * full URLs, query strings, form values, or page contents.
 */
"use strict";

const RULES = [
  ["doubleclick.net", "ads"], ["googlesyndication.com", "ads"],
  ["googleadservices.com", "ads"], ["adservice.google.com", "ads"],
  ["adnxs.com", "ads"], ["adsrvr.org", "ads"], ["adform.net", "ads"],
  ["criteo.com", "ads"], ["criteo.net", "ads"], ["taboola.com", "ads"],
  ["outbrain.com", "ads"], ["pubmatic.com", "ads"], ["openx.net", "ads"],
  ["rubiconproject.com", "ads"], ["casalemedia.com", "ads"],
  ["yieldmo.com", "ads"], ["smartadserver.com", "ads"],
  ["lijit.com", "ads"], ["sharethrough.com", "ads"], ["media.net", "ads"],
  ["advertising.com", "ads"], ["amazon-adsystem.com", "ads"],
  ["adroll.com", "ads"], ["bidswitch.net", "ads"], ["contextweb.com", "ads"],
  ["33across.com", "ads"], ["undertone.com", "ads"], ["inmobi.com", "ads"],
  ["applovin.com", "ads"], ["unityads.unity3d.com", "ads"],
  ["chartboost.com", "ads"], ["ironsrc.com", "ads"],
  ["google-analytics.com", "trackers"], ["analytics.google.com", "trackers"],
  ["googletagmanager.com", "trackers"], ["scorecardresearch.com", "trackers"],
  ["quantserve.com", "trackers"], ["hotjar.com", "trackers"],
  ["clarity.ms", "trackers"], ["segment.io", "trackers"],
  ["segment.com", "trackers"], ["mixpanel.com", "trackers"],
  ["amplitude.com", "trackers"], ["branch.io", "trackers"],
  ["appsflyer.com", "trackers"], ["adjust.com", "trackers"],
  ["facebook.net", "trackers"], ["connect.facebook.net", "trackers"],
  ["pixel.facebook.com", "trackers"], ["analytics.twitter.com", "trackers"],
  ["ads-twitter.com", "trackers"], ["analytics.tiktok.com", "trackers"],
  ["snap.licdn.com", "trackers"], ["ads.linkedin.com", "trackers"],
  ["moatads.com", "trackers"], ["eyeota.net", "trackers"],
  ["bluekai.com", "trackers"], ["demdex.net", "trackers"],
  ["everesttech.net", "trackers"], ["rlcdn.com", "trackers"],
  ["track.hubspot.com", "trackers"], ["pixel.wp.com", "trackers"],
  ["stats.wp.com", "trackers"], ["scorecardresearch.com", "trackers"],
  ["newrelic.com", "trackers"], ["nr-data.net", "trackers"],
  ["fullstory.com", "trackers"], ["mouseflow.com", "trackers"],
  ["luckyorange.com", "trackers"], ["heap.io", "trackers"],
  ["heapanalytics.com", "trackers"], ["pendo.io", "trackers"]
].filter(([domain]) => !domain.startsWith(" "));

const RULE_VERSION = "rustite-static-2026.12.1";
let enabled = true;
let exceptions = new Set();
let events = [];
let persistTimer = null;

function hostname(raw) {
  try { return new URL(raw).hostname.toLowerCase().replace(/\.$/, ""); }
  catch (_) { return ""; }
}

function matchesDomain(host, domain) {
  return host === domain || host.endsWith("." + domain);
}

function matchingRule(host) {
  for (const [domain, category] of RULES) {
    if (matchesDomain(host, domain)) return { domain, category };
  }
  return null;
}

function isExempt(pageHost, requestHost) {
  if (!pageHost || !requestHost) return true;
  if (exceptions.has(pageHost)) return true;
  for (const allowed of exceptions) {
    if (pageHost === allowed || pageHost.endsWith("." + allowed)) return true;
  }
  // Do not classify first-party assets as third-party tracking.
  return requestHost === pageHost ||
    requestHost.endsWith("." + pageHost) ||
    pageHost.endsWith("." + requestHost);
}

function persistSoon() {
  if (persistTimer !== null) return;
  persistTimer = setTimeout(() => {
    persistTimer = null;
    browser.storage.local.set({ protectionEvents: events }).catch(() => {});
  }, 1200);
}

browser.storage.local.get(["protectionEnabled", "protectionExceptions", "protectionEvents"])
  .then(saved => {
    if (typeof saved.protectionEnabled === "boolean") enabled = saved.protectionEnabled;
    if (Array.isArray(saved.protectionExceptions)) exceptions = new Set(saved.protectionExceptions);
    if (Array.isArray(saved.protectionEvents)) events = saved.protectionEvents.slice(-500);
  })
  .catch(() => {});

browser.storage.onChanged.addListener((changes, area) => {
  if (area !== "local") return;
  if (changes.protectionEnabled) enabled = changes.protectionEnabled.newValue !== false;
  if (changes.protectionExceptions) {
    exceptions = new Set(Array.isArray(changes.protectionExceptions.newValue)
      ? changes.protectionExceptions.newValue : []);
  }
  if (changes.protectionEvents) {
    events = Array.isArray(changes.protectionEvents.newValue)
      ? changes.protectionEvents.newValue.slice(-500) : [];
  }
});

browser.webRequest.onBeforeRequest.addListener(details => {
  if (!enabled || details.type === "main_frame") return {};
  const requestHost = hostname(details.url);
  const pageHost = hostname(details.documentUrl || details.originUrl || details.initiator || "");
  if (!requestHost || !pageHost || isExempt(pageHost, requestHost)) return {};
  const rule = matchingRule(requestHost);
  if (!rule) return {};

  events.push({
    pageHost,
    requestHost,
    category: rule.category,
    type: String(details.type || "other").slice(0, 32),
    time: Date.now(),
    rule: rule.domain
  });
  if (events.length > 500) events.splice(0, events.length - 500);
  persistSoon();
  return { cancel: true };
}, { urls: ["<all_urls>"] }, ["blocking"]);

browser.runtime.onMessage.addListener(message => {
  if (!message || typeof message.type !== "string") return undefined;

  if (message.type === "rustite-protection-config") {
    enabled = message.enabled !== false;
    exceptions = new Set(Array.isArray(message.exceptions)
      ? message.exceptions.filter(value => typeof value === "string") : []);
    return browser.storage.local.set({
      protectionEnabled: enabled,
      protectionExceptions: Array.from(exceptions)
    }).then(() => ({ ok: true, enabled, exceptionCount: exceptions.size }));
  }

  if (message.type === "rustite-protection-report") {
    const pageHost = typeof message.pageHost === "string" ? message.pageHost : "";
    const selected = pageHost ? events.filter(item => item.pageHost === pageHost) : events.slice();
    const ads = selected.filter(item => item.category === "ads").length;
    const trackers = selected.filter(item => item.category === "trackers").length;
    selected.sort((a, b) => b.time - a.time);
    return Promise.resolve({
      available: true,
      enabled,
      ruleVersion: RULE_VERSION,
      ruleCount: RULES.length,
      total: selected.length,
      ads,
      trackers,
      events: selected.slice(0, 30)
    });
  }

  if (message.type === "rustite-protection-clear") {
    events = [];
    if (persistTimer !== null) clearTimeout(persistTimer);
    persistTimer = null;
    return browser.storage.local.set({ protectionEvents: [] }).then(() => ({ ok: true }));
  }
  return undefined;
});
