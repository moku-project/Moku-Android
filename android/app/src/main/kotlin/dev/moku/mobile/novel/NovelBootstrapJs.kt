package dev.moku.mobile.novel

/**
 * The JS environment novel plugins expect: cheerio, htmlparser2 and dayjs shims over the WebView's DOM, and @libs
 * helpers. fetch goes through the native bridge, since CORS would block it in the page.
 */
object NovelBootstrapJs {

    val SCRIPT = """
        window.__pendingCalls = {};
        window.__fetchCallbacks = {};

        function __uid() { return 'c' + Math.random().toString(36).slice(2) + Date.now(); }

        // ---- fetch, proxied through native OkHttp (avoids CORS opaque-response issues) ----
        function fetch(url, opts) {
            return new Promise(function(resolve, reject) {
                var id = __uid();
                window.__fetchCallbacks[id] = { resolve: resolve, reject: reject };
                try {
                    AndroidBridge.nativeFetch(id, String(url), JSON.stringify(opts || {}));
                } catch (e) {
                    delete window.__fetchCallbacks[id];
                    reject(e);
                }
            });
        }

        function __resolveFetch(id, ok, status, url, body, error) {
            var cb = window.__fetchCallbacks[id];
            delete window.__fetchCallbacks[id];
            if (!cb) return;
            if (error) { cb.reject(new Error(error)); return; }
            cb.resolve({
                ok: ok, status: status, url: url,
                text: function() { return Promise.resolve(body); },
                json: function() { return Promise.resolve(JSON.parse(body)); },
            });
        }

        // ---- module registry / require() ----
        var __modules = {};

        __modules['cheerio'] = (function() {
            function wrap(nodeList) {
                var arr = Array.prototype.slice.call(nodeList);
                var self = {
                    length: arr.length,
                    each: function(fn) { arr.forEach(function(el, i) { fn.call(el, i, el); }); return self; },
                    map: function(fn) { return wrap(arr.map(function(el, i) { return fn.call(el, i, el); }).filter(Boolean)); },
                    toArray: function() { return arr; },
                    first: function() { return wrap(arr.slice(0, 1)); },
                    last: function() { return wrap(arr.slice(-1)); },
                    eq: function(i) { return wrap(arr[i] ? [arr[i]] : []); },
                    text: function() { return arr.map(function(el) { return el.textContent || ''; }).join(''); },
                    html: function() { return arr[0] ? arr[0].innerHTML : null; },
                    attr: function(name) { return arr[0] ? (arr[0].getAttribute(name) || undefined) : undefined; },
                    find: function(sel) { return wrap(arr.length ? arr[0].querySelectorAll(sel) : []); },
                    remove: function() { arr.forEach(function(el) { el.parentNode && el.parentNode.removeChild(el); }); return self; },
                    next: function() { return wrap(arr[0] && arr[0].nextElementSibling ? [arr[0].nextElementSibling] : []); },
                    parent: function() { return wrap(arr[0] && arr[0].parentElement ? [arr[0].parentElement] : []); },
                    hasClass: function(c) { return arr[0] ? arr[0].classList.contains(c) : false; },
                };
                return self;
            }
            function load(html) {
                var doc = new DOMParser().parseFromString(html, 'text/html');
                var fn = function(sel) {
                    if (typeof sel !== 'string') return wrap([sel]);
                    return wrap(doc.querySelectorAll(sel));
                };
                fn.root = function() { return wrap([doc.documentElement]); };
                return fn;
            }
            return { load: load };
        })();

        __modules['dayjs'] = (function() {
            function parseInput(v) {
                if (v === undefined || v === null) return new Date();
                if (typeof v === 'number') return new Date(v);
                var d = new Date(v);
                return isNaN(d.getTime()) ? null : d;
            }
            function shift(date, n, unit) {
                var d = new Date(date.getTime());
                switch ((unit || 'millisecond').toLowerCase().replace(/s$/, '')) {
                    case 'year': d.setFullYear(d.getFullYear() + n); break;
                    case 'month': d.setMonth(d.getMonth() + n); break;
                    case 'week': d.setDate(d.getDate() + n * 7); break;
                    case 'day': d.setDate(d.getDate() + n); break;
                    case 'hour': d.setHours(d.getHours() + n); break;
                    case 'minute': d.setMinutes(d.getMinutes() + n); break;
                    case 'second': d.setSeconds(d.getSeconds() + n); break;
                    default: d.setMilliseconds(d.getMilliseconds() + n);
                }
                return d;
            }
            function pad(n) { return n < 10 ? '0' + n : '' + n; }
            var MONTHS = ['January','February','March','April','May','June','July','August','September','October','November','December'];
            function format(d, fmt) {
                if (!d) return 'Invalid Date';
                fmt = fmt || 'YYYY-MM-DDTHH:mm:ssZ';
                if (fmt === 'LL') return MONTHS[d.getMonth()] + ' ' + d.getDate() + ', ' + d.getFullYear();
                return fmt
                    .replace('YYYY', d.getFullYear())
                    .replace('MM', pad(d.getMonth() + 1))
                    .replace('DD', pad(d.getDate()))
                    .replace('HH', pad(d.getHours()))
                    .replace('mm', pad(d.getMinutes()))
                    .replace('ss', pad(d.getSeconds()));
            }
            function wrapDate(d) {
                return {
                    isValid: function() { return d !== null; },
                    valueOf: function() { return d ? d.getTime() : NaN; },
                    unix: function() { return d ? Math.floor(d.getTime() / 1000) : NaN; },
                    toISOString: function() { return d ? d.toISOString() : 'Invalid Date'; },
                    year: function() { return d ? d.getFullYear() : NaN; },
                    month: function() { return d ? d.getMonth() : NaN; },
                    date: function() { return d ? d.getDate() : NaN; },
                    format: function(fmt) { return format(d, fmt); },
                    subtract: function(n, unit) { return wrapDate(d ? shift(d, -n, unit) : null); },
                    add: function(n, unit) { return wrapDate(d ? shift(d, n, unit) : null); },
                };
            }
            var dayjs = function(v) { return wrapDate(parseInput(v)); };
            return { __esModule: true, default: dayjs };
        })();

        __modules['@libs/fetch'] = {
            fetchApi: function(url, init) { return fetch(url, init); },
            fetchText: function(url, init) { return fetch(url, init).then(function(r) { return r.text(); }).catch(function() { return ''; }); },
        };
        __modules['@libs/novelStatus'] = {
            NovelStatus: {
                Unknown: 'Unknown', Ongoing: 'Ongoing', Completed: 'Completed', Licensed: 'Licensed',
                PublishingFinished: 'Publishing Finished', Cancelled: 'Cancelled', OnHiatus: 'On Hiatus',
            },
        };
        __modules['@libs/defaultCover'] = { defaultCover: '' };
        __modules['@libs/isAbsoluteUrl'] = { isUrlAbsolute: function(u) { return /^https?:\/\//.test(u); } };
        __modules['@libs/utils'] = {
            utf8ToBytes: function(s) { return new TextEncoder().encode(s); },
            bytesToUtf8: function(b) { return new TextDecoder().decode(b); },
        };
        __modules['@libs/storage'] = (function(ns) {
            return {
                storage: {
                    get: function(k) { try { return JSON.parse(localStorage.getItem(ns + ':' + k) || 'null'); } catch (e) { return null; } },
                    set: function(k, v) { localStorage.setItem(ns + ':' + k, JSON.stringify(v)); },
                    delete: function(k) { localStorage.removeItem(ns + ':' + k); },
                },
            };
        })('__NOVEL_NAMESPACE__');
        // @libs/aes mirrors @noble/ciphers/aes over a synchronous host call; bytes cross as base64.
        __modules['@libs/aes'] = (function() {
            function bytes(v) { return typeof v === 'string' ? new TextEncoder().encode(v) : v; }
            function b64(v) { var u = bytes(v), s = ''; for (var i = 0; i < u.length; i++) s += String.fromCharCode(u[i]); return btoa(s); }
            function unb64(s) { var b = atob(s), u = new Uint8Array(b.length); for (var i = 0; i < b.length; i++) u[i] = b.charCodeAt(i); return u; }
            function cipher(transform, key, iv, aad) {
                function run(data, encrypt) {
                    var out = AndroidBridge.aes(transform, b64(key), iv ? b64(iv) : '', aad ? b64(aad) : '', b64(data), encrypt);
                    if (out === null || out === undefined) throw new Error(transform + ' failed');
                    return unb64(out);
                }
                return { encrypt: function(d) { return run(d, true); }, decrypt: function(d) { return run(d, false); } };
            }
            function padding(opts) { return opts && opts.disablePadding ? 'NoPadding' : 'PKCS5Padding'; }
            return {
                gcm: function(key, nonce, aad) { return cipher('AES/GCM/NoPadding', key, nonce, aad); },
                cbc: function(key, iv, opts) { return cipher('AES/CBC/' + padding(opts), key, iv); },
                ctr: function(key, iv) { return cipher('AES/CTR/NoPadding', key, iv); },
                ecb: function(key, opts) { return cipher('AES/ECB/' + padding(opts), key); },
            };
        })();
        __modules['@libs/filterInputs'] = {
            FilterTypes: { TextInput: 'Text', Picker: 'Picker', CheckboxGroup: 'Checkbox', ExcludableCheckboxGroup: 'XCheckbox', Switch: 'Switch' },
        };

        // htmlparser2's callbacks over DOMParser: buffered until end(), then the tree is walked.
        __modules['htmlparser2'] = (function() {
            var VOID_ELEMENTS = { area:1, base:1, br:1, col:1, embed:1, hr:1, img:1, input:1, link:1, meta:1, param:1, source:1, track:1, wbr:1 };
            function Parser(options) {
                var opts = options || {}, buffer = '', paused = false;
                function walk(node) {
                    if (paused) return;
                    if (node.nodeType === 1) {
                        var attribs = {};
                        for (var i = 0; i < node.attributes.length; i++) {
                            attribs[node.attributes[i].name] = node.attributes[i].value;
                        }
                        if (opts.onopentag) opts.onopentag(node.tagName.toLowerCase(), attribs);
                        for (var c = 0; c < node.childNodes.length; c++) walk(node.childNodes[c]);
                        if (opts.onclosetag && !paused) opts.onclosetag(node.tagName.toLowerCase());
                    } else if (node.nodeType === 3 && opts.ontext) {
                        opts.ontext(node.nodeValue);
                    }
                }
                this.write = function(chunk) { buffer += chunk; };
                this.end = function() {
                    var body = new DOMParser().parseFromString('<body>' + buffer + '</body>', 'text/html').body;
                    for (var i = 0; i < body.childNodes.length; i++) walk(body.childNodes[i]);
                    if (opts.onend && !paused) opts.onend();
                };
                this.pause = function() { paused = true; };
                this.isVoidElement = function(name) { return !!VOID_ELEMENTS[name.toLowerCase()]; };
            }
            return { Parser: Parser };
        })();

        // Plugins bundle their own copy and fall back to it when require returns nothing.
        var __optionalModules = { '@libs/pluginError': true };
        function require(name) {
            var mod = __modules[name];
            if (mod === undefined && !__optionalModules[name]) throw new Error('novel plugin requires unsupported module: ' + name);
            return mod;
        }

        // ---- plugin call dispatch (Kotlin -> JS -> plugin -> Kotlin, promise-aware) ----
        function __callPlugin(callId, methodName, argsJson) {
            try {
                var args = JSON.parse(argsJson);
                // Plugins destructure filters like filters.genres.value, so pass their own defaults, not {}.
                if (methodName === 'popularNovels' && args[1] && typeof args[1] === 'object') {
                    args[1].filters = window.__plugin.filters || {};
                }
                var result = window.__plugin[methodName].apply(window.__plugin, args);
                Promise.resolve(result).then(function(value) {
                    AndroidBridge.onCallResult(callId, JSON.stringify(value === undefined ? null : value));
                }).catch(function(err) {
                    AndroidBridge.onCallError(callId, String(err && err.message ? err.message : err));
                });
            } catch (err) {
                AndroidBridge.onCallError(callId, String(err && err.message ? err.message : err));
            }
        }
    """.trimIndent()
}
