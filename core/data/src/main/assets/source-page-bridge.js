(function installSourceBridge() {
    'use strict';
    let pageOrigin = self.origin || location.origin;
    if (pageOrigin === 'null' && location.protocol === 'about:' && window !== window.parent) {
        try { pageOrigin = window.parent.origin; } catch (_) { /* Opaque sandbox: no parent access. */ }
    }
    if (window.__shenreadInstalled || pageOrigin !== __ORIGIN__) return;
    Object.defineProperty(window, '__shenreadInstalled', {value: true});
    if (location.search.indexOf('__shenread_transport=') >= 0 || location.search.indexOf('__shenread_worker_get=') >= 0) {
        const clean = new URL(location.href); clean.searchParams.delete('__shenread_transport');
        clean.searchParams.delete('__shenread_worker_get');
        history.replaceState(null,'',clean.href);
    }
    const native = window[__NATIVE_NAME__], key = __CAPABILITY__;
    const originalFetch = window.fetch.bind(window);
    const encode = bytes => {
        let value = '';
        for (let i = 0; i < bytes.length; i += 8192) value += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
        return btoa(value);
    };
    function capture(url, method, bytes, headers, credentials, redirect, mode) {
        return native.capture(key, JSON.stringify({url: new URL(url, document.baseURI).href,
            method: method.toUpperCase(), body: encode(bytes), headers: headers || {},
            credentials: credentials || 'same-origin', redirect: redirect || 'follow', mode: mode || 'cors'}));
    }
    function call(method, args) {
        const result = JSON.parse(native.invoke(key, method, JSON.stringify({documentUrl:document.baseURI,values:args})));
        if (!result.ok) throw new Error(result.error);
        return result.value;
    }
    // Explicit JavaScript facade: native objects and their reflection methods never enter the page.
    const java = {};
    ['md5Encode','md5Encode16','strToBytes','bytesToStr','base64Encode','base64Decode',
        'base64DecodeToByteArray','hexEncodeToString','hexDecodeToString','hexDecodeToByteArray',
        'encodeURI','htmlFormat','timeFormat','timeFormatUTC','toNumChapter','chineseNumToInt','randomUUID'].forEach(name=>{
        java[name]=function(){return JSON.parse(call('utility.'+name,Array.from(arguments)));};
    });
    const bytesToString=java.bytesToStr;
    java.bytesToStr=(value,charset)=>bytesToString(Array.from(value),charset||'UTF-8');
    ['ajax','connect','get','post','head','getString','getStringList','setContent','setBaseUrl',
        'put','log','toast','longToast','getVariable','putVariable','getSource','getArticle',
        'cacheFile','downloadFile','importScript','readTxtFile','deleteFile','getTxtInFolder',
        'openUrl','startBrowser','showBrowser','addBook',
        'unzipFile','unrarFile','un7zFile','unArchiveFile',
        'getZipStringContent','getRarStringContent','get7zStringContent'].forEach(method => {
        java[method] = function () { return call(method, Array.from(arguments)); };
    });
    // get(key) and get(url, headers) share Legado's overloaded name.
    const callbacks = new Map(), documentId = Date.now() + '-' + Math.random().toString(36).slice(2);
    let sequence = 0;
    window.__shenreadBridgeResult = function (id, result) {
        const callback = callbacks.get(id); if (!callback) return;
        callbacks.delete(id);
        if (result.ok) callback.resolve(result.value); else callback.reject(new Error(result.error));
    };
    window.__shenreadDeliverResult = function (id,result) {
        window.__shenreadBridgeResult(id,result);
        for (let i=0;i<window.frames.length;i++) {
            try { window.frames[i].__shenreadDeliverResult(id,result); } catch (_) { /* Different origin or unbridged. */ }
        }
    };
    function request(method, args) {
        return new Promise((resolve,reject) => {
            const id = documentId + '-' + (++sequence);
            callbacks.set(id,{resolve:resolve,reject:reject});
            native.request(key,method,JSON.stringify({documentUrl:document.baseURI,values:args}),id);
        });
    }
    java.run = code => request('run', [String(code)]);
    ['ajax','connect','get','post','head','getString'].forEach(method => {
        java[method + 'Await'] = function () { return request(method, Array.from(arguments)); };
    });
    ['cacheFile','downloadFile','importScript','readTxtFile','deleteFile','getTxtInFolder',
        'openUrl','startBrowser','showBrowser','addBook',
        'unzipFile','unrarFile','un7zFile','unArchiveFile',
        'getZipStringContent','getRarStringContent','get7zStringContent'].forEach(method => {
        java[method+'Await'] = function () { return request(method,Array.from(arguments)); };
    });
    java.startBrowserAwait = function () { return request('startBrowserAwait',Array.from(arguments)).then(JSON.parse); };
    java.readFile = path => JSON.parse(call('readFile',[path]));
    ['getZipByteArrayContent','getRarByteArrayContent','get7zByteArrayContent'].forEach(method=>{
        java[method]=function(){return JSON.parse(call(method,Array.from(arguments)));};
        java[method+'Await']=function(){return request(method,Array.from(arguments)).then(JSON.parse);};
    });
    java.getFile = path => ({getPath:()=>String(path),getName:()=>String(path).split('/').pop(),
        exists:()=>JSON.parse(call('getFile',[path])).exists,length:()=>JSON.parse(call('getFile',[path])).length,
        delete:()=>call('deleteFile',[path])==='true'});
    const deleteFile = java.deleteFile;
    java.deleteFile = path => deleteFile(path)==='true';
    java.source = JSON.parse(call('getSource', []));
    java.rssArticle = JSON.parse(call('getArticle', []));
    java.source.getKey = () => java.source.sourceUrl;
    java.source.getTag = () => java.source.sourceName;
    java.source.get = function () {
        return arguments.length===1 ? call('sourceGet',[arguments[0]]) : java.get.apply(java,arguments);
    };
    java.source.put = (name,value) => call('sourcePut',[name,String(value)]);
    ['Variable','LoginInfo','LoginHeader'].forEach(name => {
        java.source['get' + name] = () => call('get' + name,[]);
        java.source[(name === 'Variable' ? 'set' : 'put') + name] = value =>
            call('put' + name,[name==='Variable' && value===null ? '' : String(value)]);
    });
    java.source.putVariable = java.source.setVariable;
    java.source.removeLoginHeader = () => JSON.parse(call('source.removeLoginHeader',[]));
    java.source.removeLoginInfo = () => JSON.parse(call('source.removeLoginInfo',[]));
    ['getHeaderMap','getLoginHeaderMap','getLoginInfoMap','getLoginJs','login','evalJS',
        'refreshExplore','refreshJSLib','putConcurrent','getTemporaryVariable','setTemporaryVariable'].forEach(name => {
        java.source[name] = function () { return JSON.parse(call('source.'+name,Array.from(arguments))); };
    });
    java.source.getSource = () => java.source;
    const sourceEval=java.source.evalJS;
    java.source.evalJS=function(script,bindings){
        if(typeof bindings==='function'){
            const values={};
            Object.defineProperty(values,'put',{value:function(key,value){this[key]=value;return value;}});
            bindings.call(values,values);
            return sourceEval(script,values);
        }
        return sourceEval(script,bindings===undefined?null:bindings);
    };
    Object.keys(java).forEach(name => {
        if (typeof java[name] === 'function' && !Object.prototype.hasOwnProperty.call(java.source,name)) {
            java.source[name] = java[name].bind(java);
        }
    });
    const cache = {};
    ['put','get','getInt','getLong','getFloat','getDouble','getByteArray','putFile','getFile',
        'putMemory','getFromMemory','deleteMemory','delete'].forEach(name => {
        cache[name] = function () { return JSON.parse(call('cache.'+name,Array.from(arguments))); };
    });
    const cachePut=cache.put;
    cache.put=function(key,value,seconds) {
        if (value instanceof ArrayBuffer || ArrayBuffer.isView(value)) {
            const bytes=value instanceof ArrayBuffer ? new Uint8Array(value) :
                new Uint8Array(value.buffer,value.byteOffset,value.byteLength);
            return JSON.parse(call('cache.putBytes',[key,Array.from(bytes),seconds||0]));
        }
        return cachePut(key,value,seconds||0);
    };
    const cacheBytes=cache.getByteArray;
    cache.getByteArray=key=>{const value=cacheBytes(key);return value===null?null:new Uint8Array(value);};
    window.cache=cache;
    java.getStringList = function () { return JSON.parse(call('getStringList',Array.from(arguments))); };
    java.getStringListAwait = function () { return request('getStringList',Array.from(arguments)).then(JSON.parse); };
    java.getSource = () => java.source;
    java.getArticle = () => java.rssArticle;
    java.getRssArticle = () => java.rssArticle;
    Object.defineProperty(java.source,'variable',{get:()=>call('getVariable',[]),set:value=>call('putVariable',[String(value)])});
    window.java = java;
    window.source = java.source;
    window.rssArticle = java.rssArticle;

    function managedWorker() {
        const controller=navigator.serviceWorker&&navigator.serviceWorker.controller;
        return controller&&new URL(controller.scriptURL).searchParams.has('__shenread_worker');
    }

    // srcdoc may not receive WebKit's origin-matched document-start script. Its markup gets no secret:
    // the tiny prefix can only call a parent function when the browser grants same-origin access.
    window.__shenreadInstallFrame = frame => {
        try {
            if (frame.document && frame.location.protocol === 'about:') {
                frame.eval('(' + installSourceBridge.toString() + ')();');
            }
        } catch (_) { /* Cross-origin, opaque sandbox or restrictive CSP. */ }
    };
    const srcdocPrefix = '<script>try{parent.__shenreadInstallFrame(window)}catch(e){}<'+'/script>';
    const srcdocProperty = Object.getOwnPropertyDescriptor(HTMLIFrameElement.prototype,'srcdoc');
    if (srcdocProperty && srcdocProperty.set) Object.defineProperty(HTMLIFrameElement.prototype,'srcdoc',{
        configurable:srcdocProperty.configurable,enumerable:srcdocProperty.enumerable,get:srcdocProperty.get,
        set:function(value){return srcdocProperty.set.call(this,srcdocPrefix+String(value));}
    });
    const setAttribute = Element.prototype.setAttribute;
    Element.prototype.setAttribute = function(name,value) {
        if (this instanceof HTMLIFrameElement && String(name).toLowerCase()==='srcdoc') value=srcdocPrefix+String(value);
        return setAttribute.call(this,name,value);
    };
    const frames = new MutationObserver(records=>records.forEach(record=>record.addedNodes.forEach(node=>{
        if (node.nodeType!==1) return;
        const list=node instanceof HTMLIFrameElement?[node]:Array.from(node.querySelectorAll('iframe[srcdoc]'));
        list.forEach(frame=>{
            if (frame.hasAttribute('srcdoc')&&!frame.srcdoc.startsWith(srcdocPrefix)) frame.srcdoc=frame.srcdoc;
        });
    })));
    frames.observe(document,{childList:true,subtree:true});

    if (navigator.serviceWorker) {
        const register = navigator.serviceWorker.register.bind(navigator.serviceWorker);
        navigator.serviceWorker.register = function (url,options) {
            const original = new URL(url,document.baseURI);
            const settings = Object.assign({},options || {});
            if (!settings.scope) settings.scope = new URL('.',original).href;
            return register(native.worker(key,original.href),settings);
        };
        navigator.serviceWorker.addEventListener('message',event=>{
            const data=event.data;
            if (!data || !event.source || new URL(event.source.scriptURL).origin!==pageOrigin) return;
            if (data.session!==__SESSION__) {
                if (data.type==='shenread-worker-capture' && event.ports[0]) event.ports[0].postMessage({skip:true});
                return;
            }
            if (data.type==='shenread-worker-cancel') { native.cancel(key,data.proxy); return; }
            if (data.type!=='shenread-worker-capture' || !event.ports[0]) return;
            try { event.ports[0].postMessage({proxy:native.capture(key,JSON.stringify(data.request))}); }
            catch (error) { event.ports[0].postMessage({error:String(error.message)}); }
        });
    }

    window.fetch = async function (input, init) {
        const request = new Request(input, init);
        // A wrapped worker must see the original method/body in its FetchEvent, including Cache API keys.
        if (managedWorker()) return originalFetch(request);
        if (/^(GET|HEAD)$/i.test(request.method)) return originalFetch(request);
        const bytes = new Uint8Array(await request.clone().arrayBuffer());
        const headers = {}; request.headers.forEach((v,k) => headers[k] = v);
        const proxy = capture(request.url, request.method, bytes, headers, request.credentials, request.redirect, request.mode);
        const abort = () => native.cancel(key, proxy);
        if (request.signal.aborted) { abort(); throw new DOMException('Aborted', 'AbortError'); }
        request.signal.addEventListener('abort', abort, {once:true});
        try {
            const response = await originalFetch(proxy, {method:'GET', credentials:request.credentials,
                signal:request.signal, mode:request.mode === 'navigate' ? 'same-origin' : request.mode});
            if (request.redirect === 'error' && response.status >= 300 && response.status < 400) throw new TypeError('Redirect disallowed');
            Object.defineProperty(response, 'url', {value:request.url});
            return response;
        } catch (error) { native.cancel(key,proxy); throw error; }
        finally { request.signal.removeEventListener('abort', abort); native.release(key,proxy); }
    };
    const proto = XMLHttpRequest.prototype, open = proto.open, send = proto.send,
        header = proto.setRequestHeader, abortXhr = proto.abort;
    const states = new WeakMap();
    proto.open = function (method, url, async, user, password) {
        states.set(this, {method:String(method).toUpperCase(), url:new URL(url, document.baseURI).href,
            async:async !== false, user:user, password:password, headers:{}});
        return open.apply(this, arguments);
    };
    proto.setRequestHeader = function (name, value) {
        const state = states.get(this);
        if (state) state.headers[name] = state.headers[name] ? state.headers[name] + ', ' + value : String(value);
        return header.apply(this, arguments);
    };
    function transmit(xhr, state, bytes, contentType) {
        if (states.get(xhr) !== state || state.cancelled) return;
        if (contentType && !Object.keys(state.headers).some(k => k.toLowerCase() === 'content-type')) state.headers['Content-Type'] = contentType;
        state.proxy = capture(state.url, state.method, bytes, state.headers, xhr.withCredentials ? 'include' :
            (new URL(state.url).origin === location.origin ? 'same-origin' : 'omit'));
        const responseType = xhr.responseType, timeout = xhr.timeout, credentials = xhr.withCredentials;
        open.call(xhr, 'GET', state.proxy, state.async, state.user, state.password);
        xhr.responseType = responseType; xhr.timeout = timeout; xhr.withCredentials = credentials;
        send.call(xhr);
    }
    proto.send = function (body) {
        const state = states.get(this);
        if (managedWorker()) return send.apply(this,arguments);
        if (!state || /^(GET|HEAD)$/.test(state.method)) return send.apply(this, arguments);
        if (body == null || typeof body === 'string' || body instanceof URLSearchParams || body instanceof ArrayBuffer || ArrayBuffer.isView(body)) {
            const bytes = body == null ? new Uint8Array() : body instanceof ArrayBuffer ? new Uint8Array(body) :
                ArrayBuffer.isView(body) ? new Uint8Array(body.buffer,body.byteOffset,body.byteLength) : new TextEncoder().encode(String(body));
            transmit(this, state, bytes, body instanceof URLSearchParams ? 'application/x-www-form-urlencoded;charset=UTF-8' :
                typeof body === 'string' ? 'text/plain;charset=UTF-8' : null);
        } else {
            if (!state.async) throw new TypeError('Synchronous XHR does not support Blob/FormData capture');
            const request = new Request(state.url,{method:state.method,body:body});
            request.arrayBuffer().then(bytes => transmit(this,state,new Uint8Array(bytes),request.headers.get('Content-Type')))
                .catch(() => this.dispatchEvent(new Event('error')));
        }
    };
    proto.abort = function () {
        const state = states.get(this);
        if (state) { state.cancelled = true; if (state.proxy) native.cancel(key,state.proxy); }
        return abortXhr.apply(this, arguments);
    };
    const originalSubmit = HTMLFormElement.prototype.submit;
    async function submit(form, submitter) {
        if (managedWorker()) return originalSubmit.call(form);
        if (String((submitter && submitter.formMethod) || form.method).toUpperCase() !== 'POST') return originalSubmit.call(form);
        const data = new FormData(form);
        if (submitter && submitter.name) data.append(submitter.name,submitter.value);
        const enctype = (submitter && submitter.formEnctype) || form.enctype;
        let body = data;
        if (enctype === 'application/x-www-form-urlencoded') {
            body = new URLSearchParams(); data.forEach((v,k) => body.append(k,typeof v === 'string' ? v : v.name));
        } else if (enctype === 'text/plain') {
            body = Array.from(data.entries()).map(([k,v]) => k + '=' + (typeof v === 'string' ? v : v.name)).join('\r\n') + '\r\n';
        }
        const action = submitter && submitter.hasAttribute('formaction') ? submitter.formAction : form.action;
        const request = new Request(action,{method:'POST',body:body});
        const headers = {}; request.headers.forEach((v,k) => headers[k] = v);
        const proxy = capture(request.url,'POST',new Uint8Array(await request.arrayBuffer()),headers,'include');
        location.assign(proxy);
    }
    HTMLFormElement.prototype.submit = function () { return submit(this,null); };
    // Delegated handlers on document (including common jQuery forms) run before this window listener.
    window.addEventListener('submit', function (event) {
        if (managedWorker()) return;
        const form = event.target;
        if (String((event.submitter && event.submitter.formMethod) || form.method).toUpperCase() !== 'POST') return;
        if (event.defaultPrevented) return;
        event.preventDefault(); submit(form,event.submitter).catch(error => console.error(error));
    });
    const originalBeacon = navigator.sendBeacon && navigator.sendBeacon.bind(navigator);
    if (originalBeacon) navigator.sendBeacon = function (url, body) {
        // Queue while the document is alive; binary/form bodies use the same Request serializer.
        window.fetch(new URL(url,document.baseURI).href,{method:'POST',body:body,credentials:'include',keepalive:true})
            .catch(error => console.error(error));
        return true;
    };
})();
