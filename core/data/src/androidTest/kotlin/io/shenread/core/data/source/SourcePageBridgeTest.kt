package io.shenread.core.data.source

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Real Chromium, DNS that cannot resolve normally, and byte-level HTTP assertions. */
@RunWith(AndroidJUnit4::class)
class SourcePageBridgeTest {
    @Test fun sourceFacadeAndTypedCacheWorkInRealChromium() = runBlocking {
        val key = "page-api-" + java.util.UUID.randomUUID()
        Fixture(
            """
            try {
              source.putLoginHeader(JSON.stringify({'X-Login-Fixture':'value'}));
              if(source.getHeaderMap(true)['X-Login-Fixture']!=='value') throw Error('source headers');
              if(source.getHeaderMap('MD3-UA',true)['User-Agent']!=='MD3-UA') throw Error('MD3 user agent');
              source.removeLoginHeader();
              if(source.getHeaderMap(true)['X-Login-Fixture']) throw Error('header removal');
              source.setVariable('value');source.setVariable(null);
              if(source.getVariable()!=='') throw Error('null variable');
              source.setTemporaryVariable('temporary');
              if(source.getTemporaryVariable()!=='temporary') throw Error('temporary source variable');
              if(source.evalJS("java.md5Encode('abc')")!=='900150983cd24fb0d6963f7d28e17f72') throw Error('source eval');
              if(source.evalJS('marker',bindings=>bindings.put('marker','configured'))!=='configured') throw Error('bindings');
              cache.put('$key',new Uint8Array([0,255,128]));
              if(cache.getByteArray('$key').join(',')!=='0,255,128') throw Error('typed byte cache');
              cache.putMemory('$key-object',{value:7});
              if(cache.getFromMemory('$key-object').value!==7) throw Error('object cache');
              if(java.md5Encode('abc')!=='900150983cd24fb0d6963f7d28e17f72') throw Error('utility');
              source.refreshExplore();source.refreshJSLib();source.putConcurrent('');
              new Image().src='/done/source-api';
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}
            finally {cache.delete('$key');cache.delete('$key-object');source.removeLoginHeader();}
            """.trimIndent(),
        ).use { server ->
            val result = render(server)
            assertTrue(result.error.orEmpty(), result.isSuccessful)
            assertTrue(result.body.orEmpty(), result.body.orEmpty().endsWith("/done/source-api"))
        }
    }

    @Test fun controlledPagePostReachesWorkerWithOriginalBodyAndFallsBackOnlyOnce() = runBlocking {
        Fixture(
            """
            (async()=>{try{
              const registration=await navigator.serviceWorker.register('/worker.js');
              await navigator.serviceWorker.ready;
              if(!navigator.serviceWorker.controller) await new Promise(resolve=>
                navigator.serviceWorker.addEventListener('controllerchange',resolve,{once:true}));
              const response=await fetch('/controlled',{method:'POST',body:new Uint8Array([0,255,8])});
              if(await response.text()!=='worker-post-ok') throw Error('worker request changed');
              const fallback=await fetch('/worker-fallback',{method:'POST',body:new Uint8Array([0,255,6])});
              if(await fallback.text()!=='ok') throw Error('fallback');
              await registration.unregister();new Image().src='/done/controlled';
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent(),
            mapOf(
                "/worker.js" to """
                self.addEventListener('install',event=>event.waitUntil(self.skipWaiting()));
                self.addEventListener('activate',event=>event.waitUntil(self.clients.claim()));
                self.addEventListener('fetch',event=>{
                  if(new URL(event.request.url).pathname!=='/controlled') return;
                  event.respondWith((async()=>{
                    const bytes=new Uint8Array(await event.request.clone().arrayBuffer());
                    if(event.request.method!=='POST'||bytes.join(',')!=='0,255,8') return new Response('wrong');
                    const response=await fetch('http://api.invalid:'+location.port+'/worker-post',{
                      method:'POST',headers:{'Content-Type':'application/octet-stream'},body:bytes});
                    return new Response(await response.text()==='ok'?'worker-post-ok':'wrong');
                  })());
                });
                """.trimIndent(),
            ),
            host = "localhost",
        ).use { server ->
            assertEquals(server.url + "/done/controlled", renderNavigation(server).body)
            assertEquals(1, server.requests.count { it.header.startsWith("POST /worker-post ") })
            assertEquals(1, server.requests.count { it.header.startsWith("POST /worker-fallback ") })
            assertTrue(server.requests.none { it.header.startsWith("POST /controlled ") })
            assertArrayEquals(
                byteArrayOf(0, -1, 6),
                server.requests.single {
                    it.header.startsWith("POST /worker-fallback ")
                }.body,
            )
        }
    }

    @Test fun inheritedSrcdocGetsTheBridgeWhileSandboxedSrcdocDoesNot() = runBlocking {
        Fixture(
            """
            const answers=new Set();
            window.addEventListener('message',event=>{
              answers.add(event.data);
              if(answers.has('allowed')&&answers.has('sandboxed')) new Image().src='/done/srcdoc';
              if(event.data.indexOf('error-')===0) new Image().src='/done/'+event.data;
            });
            const allowed=document.createElement('iframe');
            allowed.srcdoc='<html><body><scr'+'ipt>typeof java!=="undefined"?java.run("1+1").then(v=>parent.postMessage(Number(v)===2?"allowed":"error-result-"+v,"*")):parent.postMessage("error-missing-srcdoc","*");</scr'+'ipt></body></html>';
            document.body.appendChild(allowed);
            const sandboxed=document.createElement('iframe');sandboxed.setAttribute('sandbox','allow-scripts');
            sandboxed.srcdoc='<html><body><scr'+'ipt>parent.postMessage(typeof java==="undefined"?"sandboxed":"error-sandbox-leak","*");</scr'+'ipt></body></html>';
            document.body.appendChild(sandboxed);
            """.trimIndent(),
        ).use { server -> assertEquals(server.url + "/done/srcdoc", render(server).body) }
    }

    @Test fun sameOriginIframeHasAsyncJavaAndBinaryPostTransport() = runBlocking {
        Fixture(
            "const frame=document.createElement('iframe');frame.src='/dir/frame';document.body.appendChild(frame);",
            mapOf(
                "/dir/frame" to """
                <html><body><script>(async()=>{try{
                  if(await java.run("'frame-result'")!=='frame-result') throw Error('frame callback');
                  if(await java.ajaxAwait('api')!=='ok') throw Error('frame base URL');
                  const r=await fetch('/frame-post',{method:'POST',body:new Uint8Array([0,255,9])});
                  new Image().src='/done/'+(await r.text()==='ok'?'frame':'wrong');
                }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();</script></body></html>
                """.trimIndent(),
            ),
        ).use { server ->
            assertEquals(server.url + "/done/frame", render(server).body)
            assertArrayEquals(
                byteArrayOf(0, -1, 9),
                server.requests.single {
                    it.header.startsWith("POST /frame-post ")
                }.body,
            )
            assertTrue(server.requests.any { it.header.startsWith("GET /dir/api ") })
        }
    }

    @Test fun crossOriginIframeNeverReceivesSourceJavaOrCaptureCapability() = runBlocking {
        Fixture(
            """
            window.addEventListener('message',e=>{new Image().src='/done/'+e.data;});
            const frame=document.createElement('iframe');frame.src='http://127.0.0.1:'+location.port+'/foreign';
            document.body.appendChild(frame);
            """.trimIndent(),
            mapOf(
                "/foreign" to """
                <html><body><script>
                const leaked=typeof java!=='undefined'||document.documentElement.innerHTML.includes(['__shenread','Installed'].join(''));
                parent.postMessage(leaked?'leaked':'isolated','*');
                </script></body></html>
                """.trimIndent(),
            ),
        ).use { server -> assertEquals(server.url + "/done/isolated", render(server).body) }
    }

    @Test fun webpageFilesReturnTextAndDecodeHexWithoutExposingNativeFiles() = runBlocking {
        Fixture(
            """
            (async()=>{try{
              const path=java.downloadFile('00ff41','https://file.test/payload.bin');
              if(JSON.stringify(java.readFile(path))!=='[0,-1,65]') throw Error('bytes');
              if(!java.getFile(path).exists()||java.getFile(path).length()!==3) throw Error('file');
              if(await java.run('java.readFile('+JSON.stringify(path)+')[2]')!=='65') throw Error('run file');
              if(!java.deleteFile(path)||java.getFile(path).exists()) throw Error('delete');
              new Image().src='/done/files';
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent(),
        ).use { server -> assertEquals(server.url + "/done/files", render(server).body) }
    }

    @Test fun serviceWorkerBinaryPostUsesSourceNetworkAndCustomDns() = runBlocking {
        Fixture(
            """
            (async()=>{try{
              const registration=await navigator.serviceWorker.register('/worker.js');
              const ready=await navigator.serviceWorker.ready;
              navigator.serviceWorker.addEventListener('message',async event=>{
                if(!event.data.answer) return;
                new Image().src='/done/'+event.data.answer;
              });
              ready.active.postMessage('run');
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent(),
            mapOf(
                "/worker.js" to """
                self.addEventListener('install',event=>event.waitUntil(self.skipWaiting()));
                self.addEventListener('activate',event=>event.waitUntil(self.clients.claim()));
                self.addEventListener('message',event=>{
                  if(event.data!=='run') return;
                  event.waitUntil((async()=>{try{
                    const r=await fetch('http://api.invalid:'+location.port+'/worker-post',{
                      method:'POST',headers:{'Content-Type':'application/octet-stream'},body:new Uint8Array([0,255,8])});
                    event.source.postMessage({answer:await r.text()==='ok'?'worker':'wrong'});
                  }catch(e){event.source.postMessage({answer:'error-'+e.message});}})());
                });
                """.trimIndent(),
            ),
            host = "localhost",
        ).use { server ->
            assertEquals(server.url + "/done/worker", checkedNavigation(server, "initial").body)
            server.script = """
                (async()=>{try{
                  const ready=await navigator.serviceWorker.ready;
                  navigator.serviceWorker.addEventListener('message',async event=>{
                    if(!event.data.answer) return;
                    await ready.unregister();new Image().src='/done/'+event.data.answer;
                  });
                  ready.active.postMessage('run');
                }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent()
            assertEquals(server.url + "/done/worker", checkedNavigation(server, "recreated").body)
            val posts = server.requests.filter { it.header.startsWith("POST /worker-post ") }
            assertEquals(2, posts.size)
            posts.forEach { assertArrayEquals(byteArrayOf(0, -1, 8), it.body) }
            assertTrue(
                server.requests.filter {
                    it.header.contains("__shenread_worker") ||
                        it.header.contains("__shenread_transport")
                }
                    .joinToString("\n") { it.header },
                server.requests.none {
                    it.header.contains("__shenread_worker") ||
                        it.header.contains("__shenread_transport")
                },
            )
        }
    }

    private suspend fun checkedNavigation(server: Fixture, stage: String): io.shenread.engine.url.HttpResult = try {
        renderNavigation(server)
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError(
            "$stage: " + server.requests.joinToString("\n") {
                it.header.substringBefore("\r\n")
            },
            error,
        )
    }

    private suspend fun renderNavigation(server: Fixture): io.shenread.engine.url.HttpResult =
        kotlinx.coroutines.withTimeout(20_000) {
            val spec = RequestSpec(server.url + "/page", dnsOverrides = mapOf("api.invalid" to listOf("127.0.0.1")))
            val transport = OkHttpHostServices(10)
            val view = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.webkit.WebView(ApplicationProvider.getApplicationContext()).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                }
            }
            val network = SourcePageTransport(view.context, { spec }, transport)
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    network.install(view)
                    view.webViewClient = object : android.webkit.WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: android.webkit.WebView,
                            request: android.webkit.WebResourceRequest,
                        ): android.webkit.WebResourceResponse? = network.intercept(request)
                            ?: interceptSourceWebRequest(spec, request, transport, network::html)
                    }
                    view.loadUrl(spec.url)
                }
                io.shenread.engine.url.HttpResult(spec.url, spec.url, server.markers.receive(), 200)
            } finally {
                kotlinx.coroutines.withContext(
                    kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.Main,
                ) {
                    network.close()
                    view.destroy()
                }
            }
        }

    @Test fun delegatedFormHandlerDoesNotAlsoSendTheDefaultFormPost() = runBlocking {
        Fixture(
            """
            document.addEventListener('submit',event=>{
              event.preventDefault();fetch('/delegate',{method:'POST',body:'handled'})
                .then(()=>{new Image().src='/done/delegate';});
            });
            const form=document.createElement('form');form.method='POST';form.action='/submit';
            document.body.appendChild(form);form.requestSubmit();
            """.trimIndent(),
        ).use { server ->
            assertEquals(server.url + "/done/delegate", render(server).body)
            assertEquals(1, server.requests.count { it.header.startsWith("POST /delegate ") })
            assertTrue(server.requests.none { it.header.startsWith("POST /submit ") })
        }
    }

    @Test fun abortingCapturedPostClosesItsNativeConnection() = runBlocking {
        Fixture(
            """
            const controller=new AbortController();
            fetch('/wait',{method:'POST',body:'pending',signal:controller.signal})
              .then(()=>{new Image().src='/done/wrong';})
              .catch(e=>{new Image().src='/done/'+e.name;});
            setTimeout(()=>controller.abort(),400);
            """.trimIndent(),
        ).use { server ->
            assertEquals(server.url + "/done/AbortError", render(server).body)
            assertTrue(server.cancelledPost.get())
            assertEquals(1, server.requests.count { it.header.startsWith("POST /wait ") })
        }
    }

    @Test fun fetchMultipartAndXhrBinaryKeepTheirMethodsBytesAndHeaders() = runBlocking {
        Fixture(
            """
            (async function(){try{
              const data=new FormData(); data.append('title','资讯');
              data.append('file',new Blob([new Uint8Array([0,255,1])]),'x.bin');
              const r=await fetch('/api',{method:'POST',body:data});
              if(await r.text()!=='ok') throw Error('fetch');
              const xhr=new XMLHttpRequest();xhr.open('POST','/xhr');
              xhr.setRequestHeader('Content-Type','application/octet-stream');
              xhr.onload=()=>{new Image().src='/done/'+(xhr.responseText==='ok'?'success':'wrong');};
              xhr.onerror=()=>{new Image().src='/done/xhr-error';};
              xhr.send(new Uint8Array([0,255,7]));
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent(),
        ).use { server ->
            val result = render(server)
            assertEquals(server.url + "/done/success", result.body)
            val form = server.requests.single { it.header.startsWith("POST /api ") }
            assertTrue(form.header.contains("multipart/form-data; boundary=", true))
            assertTrue(
                form.body.toString(Charsets.ISO_8859_1).contains(String(byteArrayOf(0, -1, 1), Charsets.ISO_8859_1)),
            )
            assertTrue(form.body.toString(Charsets.UTF_8).contains("资讯"))
            val xhr = server.requests.single { it.header.startsWith("POST /xhr ") }
            assertArrayEquals(byteArrayOf(0, -1, 7), xhr.body)
            assertTrue(xhr.header.contains("X-Source-Test: retained", true))
            assertTrue(server.requests.none { it.header.contains("__shenread_transport") })
        }
    }

    @Test fun documentStartJavaBridgeProvidesParsingSourceStateAndAsyncRun() = runBlocking {
        Fixture(
            """
            (async function(){try{
              if(typeof java==='undefined') throw Error('missing bridge');
              source.put('token','persisted');
              if(java.get('token')!=='persisted') throw Error('source state');
              const result=await java.run("source.get('token')");
              if(result!=='persisted') throw Error('async run');
              if(java.getString('b@text','<b>news</b>')!=='news') throw Error('parse');
              if(await java.ajaxAwait('/api')!=='ok') throw Error('bridge network');
              let heartbeat=false;setTimeout(()=>{heartbeat=true;},20);
              if(await java.ajaxAwait('/slow')!=='ok'||!heartbeat) throw Error('bridge blocked JavaScript');
              if(typeof java.getClass!=='undefined') throw Error('native object leak');
              new Image().src='/done/bridge';
            }catch(e){new Image().src='/done/error-'+encodeURIComponent(e.message);}})();
            """.trimIndent(),
        ).use { server ->
            assertEquals(server.url + "/done/bridge", render(server).body)
        }
    }

    @Test fun nativeFormSubmitUsesPostBodyAndLoadsItsResponse() = runBlocking {
        Fixture(
            """
            const form=document.createElement('form');form.method='POST';form.action='/submit';
            const field=document.createElement('input');field.name='q';field.value='news value';
            form.appendChild(field);document.body.appendChild(form);form.submit();
            """.trimIndent(),
        ).use { server ->
            assertEquals(server.url + "/done/form", render(server).body)
            val request = server.requests.single { it.header.startsWith("POST /submit ") }
            assertEquals("q=news+value", request.body.toString(Charsets.UTF_8))
        }
    }

    private suspend fun render(server: Fixture) = WebContentLoader(ApplicationProvider.getApplicationContext()).fetch(
        RequestSpec(
            server.url + "/page",
            dnsIp = "127.0.0.1",
            headers = mapOf("X-Source-Test" to "retained"),
            dnsOverrides = mapOf("api.invalid" to listOf("127.0.0.1")),
            timeoutMs = 10_000,
        ),
        null,
        ".*/done/.*",
    )

    @Test fun deniedCorsPreflightNeverSendsTheCrossOriginPost() = runBlocking {
        Fixture(
            """
            fetch('http://api.invalid:'+location.port+'/cross',{method:'POST',
              headers:{'Content-Type':'application/json'},body:'{}'})
              .then(()=>{new Image().src='/done/incorrect';})
              .catch(()=>{new Image().src='/done/rejected';});
            """.trimIndent(),
        ).use { server ->
            assertEquals(server.url + "/done/rejected", render(server).body)
            assertTrue(server.requests.any { it.header.startsWith("OPTIONS /cross ") })
            assertTrue(server.requests.none { it.header.startsWith("POST /cross ") })
        }
    }

    private data class Captured(val header: String, val body: ByteArray)
    private class Fixture(
        @Volatile var script: String,
        private val pages: Map<String, String> = emptyMap(),
        host: String = "page.invalid",
    ) : AutoCloseable {
        private val server = ServerSocket(0)
        val url = "http://$host:${server.localPort}"
        val requests = CopyOnWriteArrayList<Captured>()
        val cancelledPost = java.util.concurrent.atomic.AtomicBoolean()
        val markers = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use { respond(it) }
            }
        }
        private fun respond(socket: Socket) {
            socket.soTimeout = 5000
            val input = socket.getInputStream()
            val bytes = java.io.ByteArrayOutputStream()
            var tail = 0
            while (true) {
                val value = input.read()
                if (value < 0) return
                bytes.write(value)
                tail = (tail shl 8) or value
                if (tail == 0x0d0a0d0a) break
            }
            val header = bytes.toString("UTF-8")
            val length = Regex("(?im)^content-length: *([0-9]+)").find(header)?.groupValues?.get(1)?.toInt() ?: 0
            val body = ByteArray(length)
            var offset = 0
            while (offset <
                length
            ) {
                val count = input.read(body, offset, length - offset)
                if (count < 0) break
                offset += count
            }
            requests += Captured(header, body)
            if (header.startsWith("POST /wait ")) {
                cancelledPost.set(input.read() == -1)
                return
            }
            if (header.startsWith("GET /slow ")) Thread.sleep(150)
            val page = header.startsWith("GET /page ")
            val form = header.startsWith("POST /submit ")
            val path = header.substringBefore("\r\n").split(' ').getOrNull(1).orEmpty().substringBefore('?')
            if (path.startsWith("/done/")) markers.trySend(url + path)
            val response = when {
                page -> "<html><body><script>$script</script></body></html>"
                form -> "<html><body><script>new Image().src='/done/form';</script></body></html>"
                else -> pages[path] ?: "ok"
            }.toByteArray()
            runCatching {
                socket.getOutputStream().write(
                    (
                        "HTTP/1.1 200 OK\r\nContent-Type: " +
                            mime(path, page || form) +
                            "; charset=UTF-8\r\n" +
                            (
                                if (path ==
                                    "/worker-post"
                                ) {
                                    "Access-Control-Allow-Origin: $url\r\nAccess-Control-Allow-Methods: POST,GET,HEAD\r\nAccess-Control-Allow-Headers: content-type\r\n"
                                } else {
                                    ""
                                }
                                ) +
                            "Content-Length: ${response.size}\r\nConnection: close\r\n\r\n"
                        ).toByteArray() + response,
                )
            }
        }
        private fun mime(path: String, html: Boolean): String = when {
            path.endsWith(".js") -> "application/javascript"
            html || path in pages -> "text/html"
            else -> "text/plain"
        }
        override fun close() {
            server.close()
            worker.join(5000)
        }
    }
}
