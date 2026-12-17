package com.wangzan101.mika.chat

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.wangzan101.mika.cap.sandbox.FileTooLarge
import com.wangzan101.mika.cap.sandbox.SharedFile
import com.wangzan101.mika.core.cap.sandbox.ShareRules
import com.wangzan101.mika.core.workspace.GatedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * 任务交给用户的文件,放在对话里:Mika 的私有目录 files/conversation-files/<对话>/<随机>/<名字>,
 * 经 [AttachFilesProvider] 的只读地址在对话的文件卡片、侧栏「文件」和查看页里打开。
 * 不进手机的「下载」文件夹;用户点「存到手机」或明说要存时才另外导出(见 [ShareExporter])。
 * 对话删掉时整个对话的目录一起删(见 [deleteFor])。
 */
object KeptFiles {
    /** 和 attach_files.xml 里的 name 一致。 */
    private const val PATH_NAME = "kept"
    private const val DIR = "conversation-files"

    private fun root(context: Context) = File(context.filesDir, DIR)

    private fun dirOf(context: Context, conversationId: String) = File(root(context), safe(conversationId))

    /** 对话编号只当目录名用:去掉分隔符和点开头,不会跑到别的目录。 */
    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "_" }

    /** 从已过关口核实的 [file](同一个句柄)复制一份进对话;返回的 [SharedFile] 没有 savedAs(没进「下载」)。 */
    suspend fun keep(context: Context, conversationId: String, file: GatedFile, requestedName: String): SharedFile = withContext(Dispatchers.IO) {
        val name = ShareRules.fitName(requestedName)
        if (file.size > ShareRules.MAX_BYTES) throw FileTooLarge(file.size)
        val dir = File(dirOf(context, conversationId), UUID.randomUUID().toString()).apply { mkdirs() }
        val target = File(dir, name)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            file.input().use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        size += n
                        if (size > ShareRules.MAX_BYTES) throw FileTooLarge(size)
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                    }
                }
            }
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
        val uri = FileProvider.getUriForFile(context, AttachFilesProvider.authority(context.packageName), target)
        SharedFile(name, size, "", uri.toString(), digest.digest().joinToString("") { "%02x".format(it) })
    }

    /** [uri] 是不是放在对话里的文件(还没存到手机)。 */
    fun isKept(context: Context, uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority == AttachFilesProvider.authority(context.packageName) &&
            uri.pathSegments.firstOrNull() == PATH_NAME

    /** 删掉这个对话里放着的所有文件。 */
    fun deleteFor(context: Context, conversationId: String) {
        dirOf(context, conversationId).deleteRecursively()
    }
}
