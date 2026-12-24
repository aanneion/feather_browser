// ==UserScript==
// @name         Cookie Export
// @namespace    feather.examples
// @version      1.0
// @description  Export this site's cookies (including HttpOnly) to a file or a webhook
// @match        *://*/*
// @grant        GM_cookie
// @grant        GM_download
// @grant        GM_xmlhttpRequest
// @grant        GM_registerMenuCommand
// @grant        GM_getValue
// @grant        GM_setValue
// @grant        GM_notification
// @grant        GM_setClipboard
// @connect      *
// @run-at       document-idle
// ==/UserScript==

// Example for Feather Browser's GM_cookie API. Cookies come from the active
// profile's native CookieManager, so HttpOnly session cookies are included.
// Android only exposes name=value pairs: domain/path/expiry/secure/httpOnly/
// sameSite are returned as null, never guessed. The browser asks for your
// confirmation the first time this script touches cookies on each site —
// exported cookies can carry your login session, so treat the file/webhook
// like a password.

(function () {
  'use strict';

  async function collect() {
    const cookies = await GM.cookie('list', { url: location.href });
    return {
      url: location.href,
      domain: location.hostname,
      exportedAt: new Date().toISOString(),
      cookies: cookies,
    };
  }

  GM_registerMenuCommand('Export cookies to file', async () => {
    try {
      const data = await collect();
      if (!data.cookies.length) {
        GM_notification({ title: 'Cookie Export', text: 'No cookies for this site' });
        return;
      }
      const json = JSON.stringify(data, null, 2);
      const url = 'data:application/json;base64,' +
        btoa(unescape(encodeURIComponent(json)));
      GM_download({
        url: url,
        name: 'cookies-' + location.hostname + '.json',
        onload: () => GM_notification({
          title: 'Cookie Export',
          text: data.cookies.length + ' cookies saved to Downloads',
        }),
        onerror: (e) => GM_notification({
          title: 'Cookie Export',
          text: 'Export failed: ' + e,
        }),
      });
    } catch (e) {
      GM_notification({ title: 'Cookie Export', text: String(e && e.message || e) });
    }
  });

  GM_registerMenuCommand('Export cookies to clipboard', async () => {
    try {
      const data = await collect();
      if (!data.cookies.length) {
        GM_notification({ title: 'Cookie Export', text: 'No cookies for this site' });
        return;
      }
      GM_setClipboard(JSON.stringify(data, null, 2));
      GM_notification({
        title: 'Cookie Export',
        text: data.cookies.length + ' cookies copied to clipboard',
      });
    } catch (e) {
      GM_notification({ title: 'Cookie Export', text: String(e && e.message || e) });
    }
  });

  GM_registerMenuCommand('Export cookies to webhook', async () => {
    try {
      let hook = await GM.getValue('webhookUrl', '');
      hook = prompt('Webhook URL (receives a JSON POST)', hook || 'https://');
      if (!hook || hook === 'https://') return;
      await GM.setValue('webhookUrl', hook);
      const data = await collect();
      GM_xmlhttpRequest({
        method: 'POST',
        url: hook,
        headers: { 'Content-Type': 'application/json' },
        data: JSON.stringify(data),
        onload: (r) => GM_notification({
          title: 'Cookie Export',
          text: 'Webhook replied ' + r.status + ' (' + data.cookies.length + ' cookies)',
        }),
        onerror: (r) => GM_notification({
          title: 'Cookie Export',
          text: 'Webhook failed: ' + (r.error || r.status),
        }),
      });
    } catch (e) {
      GM_notification({ title: 'Cookie Export', text: String(e && e.message || e) });
    }
  });
})();
