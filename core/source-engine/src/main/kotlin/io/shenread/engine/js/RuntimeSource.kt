package io.shenread.engine.js

/** A host source attaches its public scripting facade to the operation's actual runtime. */
interface RuntimeSource {
    fun attachRuntime(runtime: JsRuntime)
    fun javaDelegate(): Any
}
