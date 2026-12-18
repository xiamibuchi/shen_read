(function () {
    'use strict';
    const session = __SESSION__, networkFetch = self.fetch.bind(self);
    const encode = bytes => {
        let value = '';
        for (let i = 0; i < bytes.length; i += 8192) value += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
        return btoa(value);
    };
    async function capture(request) {
        const windows = await self.clients.matchAll({type:'window',includeUncontrolled:true});
        const bytes = new Uint8Array(await request.clone().arrayBuffer());
        const headers = {}; request.headers.forEach((value,name) => headers[name] = value);
        const data = {url:request.url,method:request.method,body:encode(bytes),headers:headers,
            credentials:request.credentials,redirect:request.redirect,mode:request.mode};
        if (!windows.length) throw new Error('Source worker has no live page');
        // Only one page may capture a body. Broadcasting to every same-source tab leaks pending requests.
        for (const client of windows) {
            const reply = await new Promise(resolve => {
                const channel = new MessageChannel();
                const timer = setTimeout(()=>{channel.port1.close();resolve(null);},750);
                channel.port1.onmessage = event => {
                    clearTimeout(timer);channel.port1.close();resolve(event.data);
                };
                client.postMessage({type:'shenread-worker-capture',session:session,request:data},[channel.port2]);
            });
            if (!reply || reply.skip) continue;
            if (reply.error) throw new Error(reply.error);
            return {proxy:reply.proxy,client:client};
        }
        throw new Error('Source worker page is closed');
    }
    self.fetch = async function (input, init) {
        const request = new Request(input,init);
        if (!/^https?:/i.test(request.url)) return networkFetch(request);
        if (new URL(request.url).searchParams.has('__shenread_transport')) return networkFetch(request);
        // A new window has no message listener until its navigation response is available.
        if (request.method==='GET'&&request.mode==='navigate') {
            const target=new URL(request.url);target.searchParams.set('__shenread_worker_get',session);
            return networkFetch(target.href,{credentials:request.credentials,signal:request.signal});
        }
        const route = await capture(request);
        const cancel = () => route.client.postMessage({type:'shenread-worker-cancel',session:session,proxy:route.proxy});
        if (request.signal.aborted) { cancel(); throw new DOMException('Aborted','AbortError'); }
        request.signal.addEventListener('abort',cancel,{once:true});
        try {
            const response = await networkFetch(route.proxy,{method:'GET',credentials:request.credentials,
                mode:request.mode === 'navigate' ? 'same-origin' : request.mode,signal:request.signal});
            Object.defineProperty(response,'url',{value:request.url});
            return response;
        } catch (error) { cancel(); throw error; }
        finally { request.signal.removeEventListener('abort',cancel); }
    };
})();
