package com.example.userscripts

/** A script ready for injection, with its dependencies already fetched. */
data class PreparedUserScript(
    val id: Long,
    val code: String,
    val token: String,
    val requireSources: List<String> = emptyList(),
    /** name -> (mime, base64) */
    val resources: Map<String, Pair<String, String>> = emptyMap()
)

/**
 * Builds the single document-start script that runs every enabled userscript.
 *
 * Clean-room implementation of the public Tampermonkey GM API surface
 * (GM_* functions and the GM.* promise forms). The native side is reached
 * through the `FeatherUserScriptBridge` JavascriptInterface; every call
 * carries a per-script random token. The runtime captures the bridge object
 * at document start so page script cannot intercept calls by shadowing the
 * global; like all main-world userscript engines this is not an isolated
 * world, so scripts should still only run on sites they trust.
 */
object UserScriptEngine {

    const val BRIDGE_NAME = "FeatherUserScriptBridge"

    /** JSON-style string literal safe to embed in generated JS. */
    fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '<' -> out.append("\\u003c")
                '>' -> out.append("\\u003e")
                '&' -> out.append("\\u0026")
                '\u2028' -> out.append("\\u2028")
                '\u2029' -> out.append("\\u2029")
                else -> {
                    if (ch.code < 0x20) {
                        out.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    fun buildCombinedScript(scripts: List<PreparedUserScript>): String? {
        if (scripts.isEmpty()) return null
        val builder = StringBuilder()
        builder.append("(function(){\n")
        builder.append(RUNTIME)
        for (script in scripts) {
            builder.append(buildScriptBlock(script)).append('\n')
        }
        builder.append("})();")
        return builder.toString()
    }

    private fun regexArray(sources: List<String>): String =
        sources.joinToString(",", "[", "]") { "new RegExp(${quote(it)},\"i\")" }

    private fun buildScriptBlock(script: PreparedUserScript): String {
        val meta = UserScriptMetadataParser.parse(script.code)
        val excludeSources = meta.excludes.map { "^${UserScriptMatcher.globToJsRegexSource(it)}$" } +
            meta.excludeMatches.mapNotNull { UserScriptMatcher.matchPatternToRegexSource(it) }
        val matchSources = meta.matches.mapNotNull { UserScriptMatcher.matchPatternToRegexSource(it) } +
            meta.includes.map { "^${UserScriptMatcher.globToJsRegexSource(it)}$" }

        val declaredPositive = meta.matches.isNotEmpty() || meta.includes.isNotEmpty()
        if (declaredPositive && matchSources.isEmpty()) {
            // Every declared pattern was malformed: never run anywhere.
            return "(function(){ /* userscript ${script.id}: no valid @match/@include */ })();"
        }

        val resourcesJs = script.resources.entries.joinToString(",", "{", "}") { (name, mimeAndData) ->
            "${quote(name)}:{mime:${quote(mimeAndData.first)},base64:${quote(mimeAndData.second)}}"
        }
        val requiresJs = script.requireSources.joinToString("\n") { source ->
            "try{\n$source\n}catch(__reqErr){console.error('[userscript] @require failed',__reqErr);}"
        }

        return """
        (function(){
          var __url = location.href;
          var __excludes = ${regexArray(excludeSources)};
          for (var __i = 0; __i < __excludes.length; __i++) {
            if (__excludes[__i].test(__url)) return;
          }
          var __matches = ${regexArray(matchSources)};
          if (__matches.length > 0) {
            var __matched = false;
            for (var __j = 0; __j < __matches.length; __j++) {
              if (__matches[__j].test(__url)) { __matched = true; break; }
            }
            if (!__matched) return;
          }
          if (${meta.noframes} && window.self !== window.top) return;
          var __rt = window.__featherUserScripts;
          var __token = ${quote(script.token)};
          var __scriptId = ${script.id};
          var __scriptName = ${quote(meta.name)};
          var __resources = $resourcesJs;
          var unsafeWindow = window;
          var GM_info = {
            script: {
              name: ${quote(meta.name)},
              namespace: ${quote(meta.namespace)},
              version: ${quote(meta.version)},
              description: ${quote(meta.description)},
              author: ${quote(meta.author)},
              matches: ${meta.matches.joinToString(",", "[", "]") { quote(it) }},
              includes: ${meta.includes.joinToString(",", "[", "]") { quote(it) }},
              excludes: ${meta.excludes.joinToString(",", "[", "]") { quote(it) }},
              resources: Object.keys(__resources),
              connects: ${meta.connects.joinToString(",", "[", "]") { quote(it) }},
              grant: ${meta.grants.joinToString(",", "[", "]") { quote(it) }},
              runAt: ${quote(meta.runAt)},
              noframes: ${meta.noframes}
            },
            version: "1.0",
            scriptHandler: "Feather Browser",
            isIncognito: false
          };
          function __bridge() { return __rt.bridge; }
          function GM_log() { try { console.log.apply(console, arguments); } catch (e) {} }
          function GM_addStyle(css) {
            var apply = function() {
              var el = document.createElement('style');
              el.setAttribute('data-feather-userscript', __scriptName);
              el.textContent = css;
              (document.head || document.documentElement).appendChild(el);
              return el;
            };
            if (document.head || document.documentElement) return apply();
            document.addEventListener('DOMContentLoaded', apply);
            return null;
          }
          function GM_addElement(a, b, c) {
            var parent, tag, attrs;
            if (typeof a === 'string') { parent = document.head || document.documentElement; tag = a; attrs = b || {}; }
            else { parent = a; tag = b; attrs = c || {}; }
            var el = document.createElement(tag);
            for (var k in attrs) {
              if (!Object.prototype.hasOwnProperty.call(attrs, k)) continue;
              if (k === 'textContent') el.textContent = attrs[k];
              else el.setAttribute(k, attrs[k]);
            }
            parent.appendChild(el);
            return el;
          }
          function GM_getValue(key, defaultValue) {
            try {
              var raw = __bridge().getValue(__token, String(key));
              return (raw === null || raw === undefined) ? defaultValue : JSON.parse(raw);
            } catch (e) { return defaultValue; }
          }
          function GM_setValue(key, value) {
            try { __bridge().setValue(__token, String(key), JSON.stringify(value === undefined ? null : value)); } catch (e) {}
          }
          function GM_deleteValue(key) {
            try { __bridge().deleteValue(__token, String(key)); } catch (e) {}
          }
          function GM_listValues() {
            try { return JSON.parse(__bridge().listValues(__token)); } catch (e) { return []; }
          }
          var __listenerSeq = 0;
          function GM_addValueChangeListener(name, callback) {
            var id = 'l' + (++__listenerSeq) + '_' + __scriptId;
            __rt.valueListeners[id] = { scriptId: __scriptId, name: name, callback: callback };
            return id;
          }
          function GM_removeValueChangeListener(id) { delete __rt.valueListeners[id]; }
          function GM_openInTab(url, options) {
            var win = null;
            try { win = window.open(url, '_blank', 'noopener'); } catch (e) {}
            return { closed: false, close: function() { if (win) win.close(); }, onclose: null };
          }
          function GM_setClipboard(text) {
            var value = String(text);
            try {
              // Native bridge first: navigator.clipboard is secure-context
              // and permission limited in WebView.
              __bridge().setClipboard(__token, value);
              return;
            } catch (e) {}
            if (navigator.clipboard && navigator.clipboard.writeText) {
              navigator.clipboard.writeText(value).catch(function() { __rt.copyFallback(value); });
            } else {
              __rt.copyFallback(value);
            }
          }
          function GM_notification(details, ondone) {
            var opts = (typeof details === 'string') ? { text: details } : (details || {});
            try {
              __bridge().notify(__token, String(opts.title || __scriptName), String(opts.text || ''));
            } catch (e) {}
            var done = opts.ondone || ondone;
            if (typeof done === 'function') setTimeout(done, 0);
          }
          var __xhrSeq = 0;
          function GM_xmlhttpRequest(details) {
            details = details || {};
            var id = 'x' + __rt.randomId();
            __rt.xhrCallbacks[id] = function(result, error) {
              if (error) {
                if (details.onerror) details.onerror({ error: error, finalUrl: details.url, readyState: 4, status: 0 });
                return;
              }
              var response = result.responseText;
              if (details.responseType === 'json') {
                try { response = JSON.parse(result.responseText); } catch (e) { response = null; }
              }
              var event = {
                status: result.status,
                statusText: result.statusText,
                responseText: result.responseText,
                response: response,
                readyState: 4,
                finalUrl: result.finalUrl,
                responseHeaders: result.responseHeaders
              };
              if (details.onreadystatechange) { try { details.onreadystatechange(event); } catch (e) {} }
              if (result.status >= 200 && result.status < 400) {
                if (details.onload) details.onload(event);
              } else if (details.onerror) {
                details.onerror(event);
              }
            };
            var payload = {
              url: String(details.url || ''),
              method: String(details.method || 'GET').toUpperCase(),
              headers: details.headers || {},
              data: (details.data === undefined || details.data === null) ? null
                : (typeof details.data === 'string' ? details.data : JSON.stringify(details.data)),
              timeout: details.timeout || 0
            };
            try {
              __bridge().xhr(__token, id, JSON.stringify(payload), location.hostname || '');
            } catch (e) {
              delete __rt.xhrCallbacks[id];
              if (details.onerror) details.onerror({ error: String(e), finalUrl: details.url, readyState: 4, status: 0 });
            }
            return {
              abort: function() {
                try { __bridge().abortXhr(__token, id); } catch (e) {}
                delete __rt.xhrCallbacks[id];
                if (details.onabort) details.onabort();
              }
            };
          }
          function GM_download(details, filename) {
            var opts = (typeof details === 'string') ? { url: details, name: filename } : (details || {});
            var name = String(opts.name || filename || 'download');
            var nativeFallback = function() {
              try {
                __bridge().downloadUrl(__token, String(opts.url), name);
                if (opts.onload) opts.onload();
              } catch (e) {
                if (opts.onerror) opts.onerror(String(e));
              }
            };
            if (typeof fetch !== 'function') { nativeFallback(); return; }
            fetch(opts.url, { credentials: 'same-origin' })
              .then(function(r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.blob(); })
              .then(function(blob) {
                var reader = new FileReader();
                reader.onloadend = function() {
                  var base64 = String(reader.result).split(',')[1] || '';
                  try {
                    __bridge().downloadData(__token, base64, name, blob.type || 'application/octet-stream');
                    if (opts.onload) opts.onload();
                  } catch (e) { if (opts.onerror) opts.onerror(String(e)); }
                };
                reader.readAsDataURL(blob);
              })
              .catch(function() { nativeFallback(); });
          }
          function GM_getResourceText(name) {
            var res = __resources[name];
            if (!res) return undefined;
            try { return decodeURIComponent(escape(atob(res.base64))); }
            catch (e) { try { return atob(res.base64); } catch (e2) { return undefined; } }
          }
          function GM_getResourceURL(name) {
            var res = __resources[name];
            if (!res) return undefined;
            return 'data:' + res.mime + ';base64,' + res.base64;
          }
          function GM_registerMenuCommand(caption, onClick, accessKey) {
            var id = 'm' + (++__xhrSeq) + '_' + __scriptId;
            __rt.menuCommands[id] = { scriptName: __scriptName, caption: String(caption), onClick: onClick };
            __rt.renderMenu();
            return id;
          }
          function GM_unregisterMenuCommand(id) {
            delete __rt.menuCommands[id];
            __rt.renderMenu();
          }
          // GM_cookie (Violentmonkey convention). Backed by the native
          // CookieManager of the active profile, so HttpOnly cookies are
          // included, but Android only exposes name=value pairs: attribute
          // fields (domain/path/expiry/secure/httpOnly/sameSite) come back
          // as null because the platform does not reveal them.
          function GM_cookie(action, details, callback) {
            details = details || {};
            var id = 'c' + __rt.randomId();
            __rt.cookieCallbacks[id] = function(cookies, error) {
              if (typeof callback === 'function') callback(cookies, error || undefined);
            };
            var payload = {
              url: String(details.url || location.href),
              name: details.name ? String(details.name) : null,
              value: (details.value === undefined || details.value === null) ? null : String(details.value),
              domain: details.domain ? String(details.domain) : null,
              path: details.path ? String(details.path) : null,
              secure: !!details.secure,
              httpOnly: !!details.httpOnly,
              sameSite: details.sameSite ? String(details.sameSite) : null,
              expirationDate: details.expirationDate || null,
              session: !!details.session
            };
            try {
              __bridge().cookie(__token, id, String(action), JSON.stringify(payload), location.href);
            } catch (e) {
              delete __rt.cookieCallbacks[id];
              if (typeof callback === 'function') callback(null, String(e));
            }
          }
          var GM = {
            info: GM_info,
            log: function() { GM_log.apply(null, arguments); return Promise.resolve(); },
            getValue: function(k, d) { return Promise.resolve(GM_getValue(k, d)); },
            setValue: function(k, v) { GM_setValue(k, v); return Promise.resolve(); },
            deleteValue: function(k) { GM_deleteValue(k); return Promise.resolve(); },
            listValues: function() { return Promise.resolve(GM_listValues()); },
            addValueChangeListener: function(n, cb) { return Promise.resolve(GM_addValueChangeListener(n, cb)); },
            removeValueChangeListener: function(id) { GM_removeValueChangeListener(id); return Promise.resolve(); },
            openInTab: function(u, o) { return Promise.resolve(GM_openInTab(u, o)); },
            setClipboard: function(t) { GM_setClipboard(t); return Promise.resolve(); },
            notification: function(d, od) { GM_notification(d, od); return Promise.resolve(); },
            xmlHttpRequest: function(d) {
              return new Promise(function(resolve) {
                var copy = Object.assign({}, d);
                var onload = copy.onload, onerror = copy.onerror;
                copy.onload = function(r) { if (onload) onload(r); resolve(r); };
                copy.onerror = function(r) { if (onerror) onerror(r); resolve(r); };
                GM_xmlhttpRequest(copy);
              });
            },
            download: function(d, f) { GM_download(d, f); return Promise.resolve(); },
            getResourceText: function(n) { return Promise.resolve(GM_getResourceText(n)); },
            getResourceUrl: function(n) { return Promise.resolve(GM_getResourceURL(n)); },
            cookie: function(action, details) {
              return new Promise(function(resolve, reject) {
                GM_cookie(action, details, function(cookies, error) {
                  if (error) reject(new Error(error));
                  else resolve(cookies);
                });
              });
            },
            registerMenuCommand: function(c, cb, a) { return Promise.resolve(GM_registerMenuCommand(c, cb, a)); },
            unregisterMenuCommand: function(id) { GM_unregisterMenuCommand(id); return Promise.resolve(); }
          };
          var GM_xmlHttpRequest = GM_xmlhttpRequest;
          $requiresJs
          function __run() {
            try {
        ${script.code}
            } catch (e) {
              console.error('[userscript] ' + __scriptName + ' failed', e);
            }
          }
          var __runAt = ${quote(meta.runAt)};
          if (__runAt === 'document-start') {
            __run();
          } else if (__runAt === 'document-end') {
            if (document.readyState !== 'loading') __run();
            else document.addEventListener('DOMContentLoaded', __run);
          } else {
            if (document.readyState === 'complete') __run();
            else window.addEventListener('load', __run);
          }
        })();
        """.trimIndent()
    }

    // Shared per-page runtime: callback registries and the menu button.
    // Installed once per page; later injections reuse the first copy.
    private val RUNTIME = """
        if (!window.__featherUserScripts) {
          var __featherRt = {
            // Captured at document start, before page script runs, so a page
            // shadowing window.$BRIDGE_NAME cannot intercept GM calls (and
            // steal the per-script token) later.
            bridge: window.$BRIDGE_NAME,
            xhrCallbacks: {},
            cookieCallbacks: {},
            randomId: function() {
              var bytes = new Uint8Array(12);
              if (window.crypto && crypto.getRandomValues) crypto.getRandomValues(bytes);
              else for (var i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256);
              var out = '';
              for (var j = 0; j < bytes.length; j++) out += ('0' + bytes[j].toString(16)).slice(-2);
              return out;
            },
            valueListeners: {},
            menuCommands: {},
            xhrDone: function(id, resultJson, errorText) {
              var cb = __featherRt.xhrCallbacks[id];
              if (!cb) return;
              delete __featherRt.xhrCallbacks[id];
              if (errorText) { cb(null, errorText); return; }
              var result = null;
              try { result = JSON.parse(resultJson); } catch (e) {}
              cb(result, null);
            },
            cookieDone: function(id, cookiesJson, errorText) {
              var cb = __featherRt.cookieCallbacks[id];
              if (!cb) return;
              delete __featherRt.cookieCallbacks[id];
              var cookies = null;
              if (cookiesJson) { try { cookies = JSON.parse(cookiesJson); } catch (e) {} }
              cb(cookies, errorText || null);
            },
            valueChanged: function(scriptId, key, jsonValue) {
              var newValue = (jsonValue === null || jsonValue === undefined)
                ? undefined : JSON.parse(jsonValue);
              for (var id in __featherRt.valueListeners) {
                var listener = __featherRt.valueListeners[id];
                if (listener.scriptId === scriptId && listener.name === key) {
                  try { listener.callback(key, undefined, newValue, false); } catch (e) {}
                }
              }
            },
            copyFallback: function(text) {
              try {
                var ta = document.createElement('textarea');
                ta.value = text;
                ta.style.position = 'fixed';
                ta.style.opacity = '0';
                document.body.appendChild(ta);
                ta.focus();
                ta.select();
                document.execCommand('copy');
                document.body.removeChild(ta);
              } catch (e) {}
            },
            renderMenu: function() {
              try {
                var ids = Object.keys(__featherRt.menuCommands);
                var button = document.getElementById('feather-userscript-menu-button');
                if (ids.length === 0) {
                  if (button) button.remove();
                  var oldList = document.getElementById('feather-userscript-menu-list');
                  if (oldList) oldList.remove();
                  return;
                }
                if (!document.documentElement) {
                  document.addEventListener('DOMContentLoaded', __featherRt.renderMenu);
                  return;
                }
                if (!button) {
                  button = document.createElement('div');
                  button.id = 'feather-userscript-menu-button';
                  button.textContent = '\u2699';
                  button.style.cssText = 'position:fixed;z-index:2147483647;' +
                    'width:38px;height:38px;border-radius:19px;background:rgba(24,24,28,0.88);' +
                    'color:#fff;display:flex;align-items:center;justify-content:center;' +
                    'font:16px sans-serif;box-shadow:0 2px 8px rgba(0,0,0,0.4);cursor:pointer;' +
                    'touch-action:none;user-select:none;-webkit-user-select:none;';
                  var list = document.createElement('div');
                  list.id = 'feather-userscript-menu-list';
                  list.style.cssText = 'position:fixed;z-index:2147483647;' +
                    'background:#1f1f23;color:#fff;border-radius:10px;display:none;min-width:200px;' +
                    'font:13px sans-serif;overflow:hidden;box-shadow:0 2px 12px rgba(0,0,0,0.5);';
                  document.documentElement.appendChild(button);
                  document.documentElement.appendChild(list);
                  var place = function() {
                    var pos = __featherRt.menuPos;
                    var x = pos ? pos.x : window.innerWidth - 50;
                    var y = pos ? pos.y : window.innerHeight - 134;
                    x = Math.max(4, Math.min(x, window.innerWidth - 42));
                    y = Math.max(4, Math.min(y, window.innerHeight - 42));
                    __featherRt.menuPos = { x: x, y: y };
                    button.style.left = x + 'px';
                    button.style.top = y + 'px';
                    var scale = Math.max(1, Math.min(3, window.innerWidth / 420));
                    button.style.transform = 'scale(' + scale + ')';
                    button.style.transformOrigin = 'bottom right';
                    list.style.transform = 'scale(' + scale + ')';
                    list.style.transformOrigin = 'bottom right';
                    var listW = Math.max(list.offsetWidth || 200, 200);
                    var listH = list.offsetHeight || 120;
                    var lx = Math.max(4, Math.min(x + 38 - listW, window.innerWidth - listW - 4));
                    // Scaled button visual extends above its layout box;
                    // keep the list clear of it so the opening tap cannot
                    // fall through onto a menu item.
                    var ly = y - (scale - 1) * 38 - listH - 8;
                    if (ly < 4) ly = Math.min(y + 46, window.innerHeight - listH - 4);
                    list.style.left = lx + 'px';
                    list.style.top = Math.max(4, ly) + 'px';
                  };
                  __featherRt.placeMenu = place;
                  place();
                  window.addEventListener('resize', place);
                  var drag = null;
                  button.addEventListener('pointerdown', function(ev) {
                    drag = {
                      startX: ev.clientX, startY: ev.clientY,
                      origX: __featherRt.menuPos.x, origY: __featherRt.menuPos.y,
                      moved: false
                    };
                    try { button.setPointerCapture(ev.pointerId); } catch (e) {}
                    ev.preventDefault();
                  });
                  button.addEventListener('pointermove', function(ev) {
                    if (!drag) return;
                    var dx = ev.clientX - drag.startX;
                    var dy = ev.clientY - drag.startY;
                    if (Math.abs(dx) + Math.abs(dy) > 14) drag.moved = true;
                    if (drag.moved) {
                      __featherRt.menuPos = { x: drag.origX + dx, y: drag.origY + dy };
                      place();
                    }
                  });
                  button.addEventListener('pointerup', function(ev) {
                    var wasDrag = drag && drag.moved;
                    drag = null;
                    if (!wasDrag) {
                      list.style.display = list.style.display === 'none' ? 'block' : 'none';
                      if (list.style.display === 'block') place();
                    }
                  });
                  button.addEventListener('pointercancel', function() { drag = null; });
                }
                var menuList = document.getElementById('feather-userscript-menu-list');
                menuList.innerHTML = '';
                ids.forEach(function(id) {
                  var command = __featherRt.menuCommands[id];
                  var item = document.createElement('div');
                  item.textContent = command.caption;
                  item.style.cssText = 'padding:10px 14px;border-bottom:1px solid rgba(255,255,255,0.08);cursor:pointer;';
                  item.addEventListener('click', function() {
                    menuList.style.display = 'none';
                    try { command.onClick(); } catch (e) {}
                  });
                  menuList.appendChild(item);
                });
              } catch (e) {}
            }
          };
          try {
            Object.defineProperty(window, '__featherUserScripts', { value: __featherRt });
          } catch (e) {
            window.__featherUserScripts = __featherRt;
          }
        }
    """.trimIndent() + "\n"
}
