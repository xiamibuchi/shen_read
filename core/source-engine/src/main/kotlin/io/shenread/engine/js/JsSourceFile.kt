package io.shenread.engine.js

/** A script file value; it exposes neither a native File nor the host implementation. */
class JsSourceFile internal constructor(
    private val host: HostServices,
    private val sourceKey: String?,
    private val path: String,
) {
    fun exists(): Boolean = host.sourceFileExists(path, sourceKey)
    fun length(): Long = host.sourceFileLength(path, sourceKey)
    fun getPath(): String = path
    fun getAbsolutePath(): String = path
    fun getName(): String = path.substringAfterLast('/')
    fun delete(): Boolean = host.sourceDeleteFile(path, sourceKey)
}
