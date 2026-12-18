package io.shenread.engine.js

import com.script.rhino.CatchableNativeJavaObject
import org.htmlunit.corejs.javascript.BaseFunction
import org.htmlunit.corejs.javascript.Context
import org.htmlunit.corejs.javascript.Function
import org.htmlunit.corejs.javascript.Scriptable
import org.htmlunit.corejs.javascript.ScriptableObject
import org.htmlunit.corejs.javascript.VarScope

/** BaseSource inherits JsExtensions: unknown facade methods delegate to the same operation's java binding. */
internal class RuntimeSourceObject(scope: VarScope?, value: Any, type: Class<*>?) :
    CatchableNativeJavaObject(scope, value, type) {
    private val delegate by lazy { Context.toObject((value as RuntimeSource).javaDelegate(), scope) }
    override fun has(name: String, start: Scriptable): Boolean = super.has(name, start) || delegate.has(name, delegate)
    override fun get(name: String, start: Scriptable): Any? {
        if (super.has(name, start)) return super.get(name, start)
        val member = ScriptableObject.getProperty(delegate, name)
        return if (member is Function) {
            object : BaseFunction() {
                override fun call(cx: Context, scope: VarScope, target: Scriptable, args: Array<Any>): Any? =
                    member.call(cx, scope, delegate, args)
            }
        } else {
            member
        }
    }
}
