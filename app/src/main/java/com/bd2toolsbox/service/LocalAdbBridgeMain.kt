package com.bd2toolsbox.service

import android.system.Os
import android.system.OsConstants
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbBridgePolicy
import com.bd2toolsbox.core.fileaccess.localadb.LocalAdbBridgeProtocol
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 经本机无线调试 `adbd` 通过 `app_process` 启动的持久化桥接守护进程（运行在 `uid=2000`）。
 *
 * 启动协议：
 * 1. 从标准输入读取一行随机 256-bit 十六进制会话令牌（绝不出现在命令行参数中）；
 * 2. 绑定 `127.0.0.1:0` 临时端口；
 * 3. 向标准输出打印 `BD2_BRIDGE_READY port=... uid=... pid=... proto=1` 并刷新；
 * 4. 立即将 fd 0/1/2 重定向至 `/dev/null`，释放 ADB shell 管道并转入后台常驻，
 *    使桥接在 Wi-Fi 断开或关闭无线调试后仍可持续工作直至手机重启。
 */
object LocalAdbBridgeMain {

    /** 抽象桥接后端以便服务端循环在 JVM 单测中直接测试而无需 Binder/Android 运行时。 */
    internal interface Operations {
        fun processUid(): Int
        fun lastError(): String?
        fun drainDiagnosticLogs(): String
        fun canWriteTarget(destFilePath: String): Boolean
        fun copyFile(sourcePath: String, destPath: String): Boolean
        fun copyDirectory(sourceDirPath: String, destDirPath: String): Boolean
        fun listBundleDirectoryPaged(sharedDirPath: String, offset: Int, limit: Int): String
        fun statBundles(sharedDirPath: String, bundleNames: Array<String>): String
        fun isPackageRunning(packageName: String): Boolean
        fun forceStopPackage(packageName: String): Boolean
    }

    private class ShizukuServiceOperations(
        private val delegate: ShizukuFileService = ShizukuFileService(null),
    ) : Operations {
        override fun processUid(): Int = delegate.processUid()
        override fun lastError(): String? = delegate.lastError()
        override fun drainDiagnosticLogs(): String = delegate.drainDiagnosticLogs()
        override fun canWriteTarget(destFilePath: String): Boolean = delegate.canWriteTarget(destFilePath)
        override fun copyFile(sourcePath: String, destPath: String): Boolean = delegate.copyFile(sourcePath, destPath)
        override fun copyDirectory(sourceDirPath: String, destDirPath: String): Boolean =
            delegate.copyDirectory(sourceDirPath, destDirPath)
        override fun listBundleDirectoryPaged(sharedDirPath: String, offset: Int, limit: Int): String =
            delegate.listBundleDirectoryPaged(sharedDirPath, offset, limit)
        override fun statBundles(sharedDirPath: String, bundleNames: Array<String>): String =
            delegate.statBundles(sharedDirPath, bundleNames)
        override fun isPackageRunning(packageName: String): Boolean = delegate.isPackageRunning(packageName)
        override fun forceStopPackage(packageName: String): Boolean = delegate.forceStopPackage(packageName)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val token = try {
            BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8)).readLine()?.trim()
        } catch (_: Exception) {
            null
        }
        if (token.isNullOrBlank() || token.length < 32) {
            System.err.println("BD2_BRIDGE_ERROR missing_token")
            System.exit(2)
            return
        }

        val ops = ShizukuServiceOperations()
        val server = BridgeServer(token = token, ops = ops)
        try {
            val port = server.bind()
            val uid = runCatching { Os.getuid() }.getOrDefault(-1)
            val pid = runCatching { Os.getpid() }.getOrDefault(-1)
            System.out.println(LocalAdbBridgeProtocol.formatReadyLine(port, uid, pid))
            System.out.flush()
            detachStdioToDevNull()
            server.serveLoop()
        } catch (t: Throwable) {
            runCatching {
                System.err.println("BD2_BRIDGE_ERROR ${t.javaClass.simpleName}: ${t.message}")
                System.err.flush()
            }
            System.exit(1)
        } finally {
            server.stop()
        }
        System.exit(0)
    }

    private fun detachStdioToDevNull() {
        runCatching {
            val nullStream = PrintStream(object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            })
            System.setOut(nullStream)
            System.setErr(nullStream)
        }
        runCatching {
            val fd = Os.open("/dev/null", OsConstants.O_RDWR, 0)
            try {
                Os.dup2(fd, 0)
                Os.dup2(fd, 1)
                Os.dup2(fd, 2)
            } finally {
                Os.close(fd)
            }
        }
    }

    /** 独立可测试的回环 TCP 桥接服务器。 */
    internal class BridgeServer(
        private val token: String,
        private val ops: Operations,
        private val extraAllowedRoots: List<String> = emptyList(),
    ) {
        private val running = AtomicBoolean(false)
        @Volatile
        private var serverSocket: ServerSocket? = null
        private val executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "bd2-adb-bridge-worker").apply { isDaemon = true }
        }

        fun bind(): Int {
            val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            serverSocket = socket
            running.set(true)
            return socket.localPort
        }

        fun serveLoop() {
            val server = serverSocket ?: return
            while (running.get() && !server.isClosed) {
                val client = try {
                    server.accept()
                } catch (_: Exception) {
                    if (!running.get() || server.isClosed) break
                    continue
                }
                executor.execute { handleClient(client) }
            }
        }

        fun stop() {
            running.set(false)
            runCatching { serverSocket?.close() }
            executor.shutdownNow()
        }

        private fun handleClient(socket: Socket) {
            try {
                socket.tcpNoDelay = true
                socket.soTimeout = 120_000
                val input = DataInputStream(BufferedInputStream(socket.getInputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
                val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
                // 支持同一条回环 TCP 连接复用多次请求（短连接客户端发完关闭即优雅 EOF 退出）
                while (running.get() && !socket.isClosed) {
                    val req = try {
                        LocalAdbBridgeProtocol.readRequest(input)
                    } catch (_: EOFException) {
                        break
                    }
                    if (!LocalAdbBridgeProtocol.constantTimeTokenEquals(token, req.token)) {
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_AUTH_FAILED,
                            "unauthorized".toByteArray(Charsets.UTF_8),
                        )
                        return
                    }
                    val keepAlive = dispatch(req, output)
                    if (!keepAlive) break
                }
            } catch (_: Exception) {
                // Connection closed or malformed request.
            } finally {
                runCatching { socket.close() }
            }
        }

        private fun dispatch(req: LocalAdbBridgeProtocol.Request, output: DataOutputStream): Boolean {
            try {
                when (req.opCode) {
                    LocalAdbBridgeProtocol.OP_PING -> {
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, byteArrayOf(1))
                    }

                    LocalAdbBridgeProtocol.OP_PROCESS_UID -> {
                        val baos = ByteArrayOutputStream(4)
                        DataOutputStream(baos).writeInt(ops.processUid())
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, baos.toByteArray())
                    }

                    LocalAdbBridgeProtocol.OP_LAST_ERROR -> {
                        val text = ops.lastError().orEmpty()
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            text.toByteArray(Charsets.UTF_8),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_DRAIN_LOGS -> {
                        val logs = ops.drainDiagnosticLogs()
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            logs.toByteArray(Charsets.UTF_8),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_CAN_WRITE -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val dest = args.getOrNull(0)
                        if (!LocalAdbBridgePolicy.isAllowedPath(dest, extraAllowedRoots)) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val ok = ops.canWriteTarget(dest!!)
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, byteArrayOf(if (ok) 1 else 0))
                    }

                    LocalAdbBridgeProtocol.OP_COPY_FILE -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val src = args.getOrNull(0)
                        val dst = args.getOrNull(1)
                        if (!LocalAdbBridgePolicy.isAllowedPath(src, extraAllowedRoots) ||
                            !LocalAdbBridgePolicy.isAllowedPath(dst, extraAllowedRoots)
                        ) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val ok = ops.copyFile(src!!, dst!!)
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, byteArrayOf(if (ok) 1 else 0))
                    }

                    LocalAdbBridgeProtocol.OP_COPY_DIR -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val src = args.getOrNull(0)
                        val dst = args.getOrNull(1)
                        if (!LocalAdbBridgePolicy.isAllowedPath(src, extraAllowedRoots) ||
                            !LocalAdbBridgePolicy.isAllowedPath(dst, extraAllowedRoots)
                        ) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val ok = ops.copyDirectory(src!!, dst!!)
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, byteArrayOf(if (ok) 1 else 0))
                    }

                    LocalAdbBridgeProtocol.OP_LIST_PAGED -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val dir = args.getOrNull(0)
                        val offset = args.getOrNull(1)?.toIntOrNull() ?: 0
                        val limit = args.getOrNull(2)?.toIntOrNull() ?: 500
                        if (!LocalAdbBridgePolicy.isAllowedPath(dir, extraAllowedRoots)) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val json = ops.listBundleDirectoryPaged(dir!!, offset, limit)
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            json.toByteArray(Charsets.UTF_8),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_STAT_BUNDLES -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val dir = args.getOrNull(0)
                        if (!LocalAdbBridgePolicy.isAllowedPath(dir, extraAllowedRoots)) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val names = if (args.size > 1) args.subList(1, args.size).toTypedArray() else emptyArray()
                        val json = ops.statBundles(dir!!, names)
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            json.toByteArray(Charsets.UTF_8),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_READ_FILE -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val path = args.getOrNull(0)
                        if (!LocalAdbBridgePolicy.isAllowedPath(path, extraAllowedRoots)) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        val file = File(path!!)
                        if (!file.isFile || !file.canRead()) {
                            writeError(output, "file_unavailable")
                            return true
                        }
                        val size = file.length()
                        output.writeByte(LocalAdbBridgeProtocol.STATUS_OK.toInt())
                        output.writeLong(size)
                        file.inputStream().use { fis ->
                            val buf = ByteArray(LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES)
                            var remaining = size
                            while (remaining > 0L) {
                                val toRead = minOf(remaining, buf.size.toLong()).toInt()
                                val n = fis.read(buf, 0, toRead)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                remaining -= n
                            }
                        }
                        output.flush()
                    }

                    LocalAdbBridgeProtocol.OP_READ_FILE_RANGE -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val path = args.getOrNull(0)
                        val offset = args.getOrNull(1)?.toLongOrNull()
                        val length = args.getOrNull(2)?.toIntOrNull()
                        if (!LocalAdbBridgePolicy.isAllowedPath(path, extraAllowedRoots)) {
                            writeError(output, "path_not_allowed")
                            return true
                        }
                        if (offset == null || offset < 0L || length == null ||
                            length !in 0..LocalAdbBridgeProtocol.MAX_RANGE_READ_BYTES
                        ) {
                            writeError(output, "invalid_range")
                            return true
                        }
                        val file = File(path!!)
                        if (!file.isFile || !file.canRead()) {
                            writeError(output, "file_unavailable")
                            return true
                        }
                        RandomAccessFile(file, "r").use { raf ->
                            val fileSize = raf.length()
                            val toRead = if (offset >= fileSize) 0 else minOf(length.toLong(), fileSize - offset).toInt()
                            val buf = ByteArray(toRead)
                            var filled = 0
                            if (toRead > 0) {
                                raf.seek(offset)
                                while (filled < toRead) {
                                    val n = raf.read(buf, filled, toRead - filled)
                                    if (n < 0) break
                                    filled += n
                                }
                            }
                            val baos = ByteArrayOutputStream(12 + filled)
                            val dos = DataOutputStream(baos)
                            dos.writeLong(fileSize)
                            dos.writeInt(filled)
                            if (filled > 0) dos.write(buf, 0, filled)
                            dos.flush()
                            LocalAdbBridgeProtocol.writeResponse(
                                output,
                                LocalAdbBridgeProtocol.STATUS_OK,
                                baos.toByteArray(),
                            )
                        }
                    }

                    LocalAdbBridgeProtocol.OP_IS_PACKAGE_RUNNING -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val pkg = args.getOrNull(0)
                        if (!LocalAdbBridgePolicy.isValidPackageName(pkg)) {
                            writeError(output, "invalid_package")
                            return true
                        }
                        val runningPkg = ops.isPackageRunning(pkg!!)
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            byteArrayOf(if (runningPkg) 1 else 0),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_FORCE_STOP_PACKAGE -> {
                        val args = LocalAdbBridgeProtocol.decodeStrings(req.payload)
                        val pkg = args.getOrNull(0)
                        if (!LocalAdbBridgePolicy.isAllowedForceStopPackage(pkg)) {
                            writeError(output, "package_not_allowed")
                            return true
                        }
                        val stopped = ops.forceStopPackage(pkg!!)
                        LocalAdbBridgeProtocol.writeResponse(
                            output,
                            LocalAdbBridgeProtocol.STATUS_OK,
                            byteArrayOf(if (stopped) 1 else 0),
                        )
                    }

                    LocalAdbBridgeProtocol.OP_SHUTDOWN -> {
                        LocalAdbBridgeProtocol.writeResponse(output, LocalAdbBridgeProtocol.STATUS_OK, byteArrayOf(1))
                        stop()
                        return false
                    }

                    else -> writeError(output, "unknown_op_${req.opCode}")
                }
                return true
            } catch (e: Exception) {
                writeError(output, "${e.javaClass.simpleName}: ${e.message ?: "error"}")
                return true
            }
        }

        private fun writeError(output: DataOutputStream, message: String) {
            LocalAdbBridgeProtocol.writeResponse(
                output,
                LocalAdbBridgeProtocol.STATUS_ERROR,
                message.toByteArray(Charsets.UTF_8),
            )
        }
    }
}
