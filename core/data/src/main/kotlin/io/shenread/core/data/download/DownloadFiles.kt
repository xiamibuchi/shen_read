package io.shenread.core.data.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.database.entity.DownloadTaskEntity
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** One durable file layout for ordinary files, direct media and library transfers. */
@Singleton
class DownloadFiles @Inject constructor(@ApplicationContext private val context: Context) {
    fun directory(id: Long): File {
        require(id > 0)
        return File(context.filesDir, "downloads/$id")
    }

    fun partial(task: DownloadTaskEntity): File {
        val target = File(
            directory(task.id),
            if (task.fileName ==
                "download.part"
            ) {
                ".download.part"
            } else {
                "download.part"
            },
        )
        val old = File(directory(task.id), task.fileName + ".part")
        if (!target.exists() && old.isFile && old != target) check(old.renameTo(target)) { "无法恢复下载临时文件" }
        return target
    }

    fun completed(task: DownloadTaskEntity): File = File(directory(task.id), task.fileName)

    fun discard(id: Long) {
        check(directory(id).deleteRecursively()) { "无法删除下载文件" }
    }

    companion object {
        fun publish(partial: File, target: File) {
            require(partial.parentFile?.canonicalFile == target.parentFile?.canonicalFile)
            check(partial.renameTo(target)) { "下载完成但无法保存文件" }
        }
    }
}
