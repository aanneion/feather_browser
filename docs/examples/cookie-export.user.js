// ==UserScript==
// @name         Cookie Export
// @namespace    feather.examples
// @version      1.2
// @description  Export this site's cookies (including HttpOnly) to clipboard or a webhook, as JSON or text
// @match        *://*/*
// @grant        GM_cookie
// @grant        GM_xmlhttpRequest
// @grant        GM_registerMenuCommand
// @grant        GM_unregisterMenuCommand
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
// exported cookies can carry your login session, so treat the export
// like a password.
//
// Formats (toggle in the menu, remembered per script):
//   json — { url, domain, exportedAt, cookies: [{ name, value, ... }] }
//   text — Cookie header string: name=value; name2=value2
// Text is a header string, not Netscape cookies.txt: Android does not
// reveal cookie attributes, and fabricating domain/path/expiry defaults
// would produce a file that looks authoritative but is not.

(function () {
  'use strict';

  async function getFormat() {
    const format = await GM.getValue('exportFormat', 'json');
    return format === 'text' ? 'text' : 'json';
  }

  async function collect() {
    const cookies = await GM.cookie('list', { url: location.href });
    return {
      url: location.href,
      domain: location.hostname,
      exportedAt: new Date().toISOString(),
      cookies: cookies,
    };
  }

  function render(data, format) {
    if (format === 'text') {
      return data.cookies.map((c) => c.name + '=' + c.value).join('; ');
    }
    return JSON.stringify(data, null, 2);
  }

  function notify(text) {
    GM_notification({ title: 'Cookie Export', text: text });
  }

  let formatCommandId = null;

  async function registerFormatCommand() {
    const format = await getFormat();
    if (formatCommandId !== null) GM_unregisterMenuCommand(formatCommandId);
    formatCommandId = GM_registerMenuCommand(
      'Export format: ' + format + ' (tap to switch)',
      async () => {
        const next = (await getFormat()) === 'json' ? 'text' : 'json';
        await GM.setValue('exportFormat', next);
        await registerFormatCommand();
        notify('Export format set to ' + next);
      }
    );
  }

  async function registerCommands() {
    await registerFormatCommand();

    GM_registerMenuCommand('Export cookies to clipboard', async () => {
      try {
        const data = await collect();
        if (!data.cookies.length) {
          notify('No cookies for this site');
          return;
        }
        const format = await getFormat();
        GM_setClipboard(render(data, format));
        notify(data.cookies.length + ' cookies copied to clipboard (' + format + ')');
      } catch (e) {
        notify(String(e && e.message || e));
      }
    });

    GM_registerMenuCommand('Export cookies to webhook', async () => {
      try {
        let hook = await GM.getValue('webhookUrl', '');
        hook = prompt('Webhook URL (receives a POST)', hook || 'https://');
        if (!hook || hook === 'https://') return;
        await GM.setValue('webhookUrl', hook);
        const data = await collect();
        if (!data.cookies.length) {
          notify('No cookies for this site');
          return;
        }
        const format = await getFormat();
        GM_xmlhttpRequest({
          method: 'POST',
          url: hook,
          headers: {
            'Content-Type': format === 'text' ? 'text/plain' : 'application/json',
          },
          data: render(data, format),
          onload: (r) => notify(
            'Webhook replied ' + r.status + ' (' + data.cookies.length +
            ' cookies, ' + format + ')'
          ),
          onerror: (r) => notify('Webhook failed: ' + (r.error || r.status)),
        });
      } catch (e) {
        notify(String(e && e.message || e));
      }
    });
  }

  registerCommands();
})();
