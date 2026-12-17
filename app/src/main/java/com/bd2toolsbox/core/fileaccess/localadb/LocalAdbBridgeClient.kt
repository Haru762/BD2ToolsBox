package com.bd2toolsbox.core.fileaccess.localadb

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 与本机 `127.0.0.1:<port>` 上运行的 `LocalAdbBridgeMain`（uid=2000）通信的轻量 TCP 客户端。
 *
 * 每次调用建立短连接（回环 TCP 延迟 < 0.3ms），天然支持多线程并发扫描，
 * 无共享流锁争用，也避免长连接半开假死。
 */
internal class LocalAdbBridgeClient(
    val port: Int,
    val token: String,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    private fun <T> withSocket(
        opReadTimeoutMs: Int = readTimeoutMs,
        block: (DataInputStream, DataOutputStream) -> T,
    ): T {
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.soTimeout = opReadTimeoutMs
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), connectTimeoutMs)
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
            block(input, output)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun callSimple(
        opCode: Byte,
        payload: ByteArray = ByteArray(0),
        opReadTimeoutMs: Int = readTimeoutMs,
    ): LocalAdbBridgeProtocol.Response = withSocket(opReadTimeoutMs) { input, output ->
        LocalAdbBridgeProtocol.writeRequest(output, token, opCode, payload)
        LocalAdbBridgeProtocol.readResponse(input)
    }

    fun ping(timeoutMs: Int = 1_000): Boolean = runCatching {
        val resp = callSimple(LocalAdbBridgeProtocol.OP_PING, opReadTimeoutMs = timeoutMs)
        resp.status == LocalAdbBridgeProtocol.STATUS_OK
    }.getOrDefault(false)

    fun processUid(): Int? = runCatching {
        val resp = callSimple(LocalAdbBridgeProtocol.OP_PROCESS_UID, opReadTimeoutMs = 2_000)
        if (resp.status == LocalAdbBridgeProtocol.STATUS_OK && resp.payload.size == 4) {
            DataInputStream(java.io.ByteArrayInputStream(resp.payload)).readInt()
        } else null
    }.getOrNull()

    fun lastError(): String? = runCatching {
        val resp = callSimple(LocalAdbBridgeProtocol.OP_LAST_ERROR, opReadTimeoutMs = 2_000)
        if (resp.status == LocalAdbBridgeProtocol.STATUS_OK) {
            String(resp.payload, Charsets.UTF_8).trim().takeIf { it.isNotBlank() }
        } else null
    }.getOrNull()

    fun drainDiagnosticLogs(): String = runCatching {
        val resp = callSimple(LocalAdbBridgeProtocol.OP_DRAIN_LOGS, opReadTimeoutMs = 3_000)
        if (resp.status == LocalAdbBridgeProtocol.STATUS_OK) {
            String(resp.payload, Charsets.UTF_8)
        } else ""
    }.getOrDefault("")

    fun canWriteTarget(destFilePath: String): Boolean {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_CAN_WRITE,
            LocalAdbBridgeProtocol.encodeStrings(destFilePath),
            opReadTimeoutMs = 5_000,
        )
        return resp.status == LocalAdbBridgeProtocol.STATUS_OK &&
            resp.payload.isNotEmpty() && resp.payload[0] == 1.toByte()
    }

    fun copyFile(sourcePath: String, destPath: String): Boolean {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_COPY_FILE,
            LocalAdbBridgeProtocol.encodeStrings(sourcePath, destPath),
            opReadTimeoutMs = LARGE_IO_TIMEOUT_MS,
        )
        return resp.status == LocalAdbBridgeProtocol.STATUS_OK &&
            resp.payload.isNotEmpty() && resp.payload[0] == 1.toByte()
    }

    fun copyDirectory(sourceDirPath: String, destDirPath: String): Boolean {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_COPY_DIR,
            LocalAdbBridgeProtocol.encodeStrings(sourceDirPath, destDirPath),
            opReadTimeoutMs = LARGE_IO_TIMEOUT_MS,
        )
        return resp.status == LocalAdbBridgeProtocol.STATUS_OK &&
            resp.payload.isNotEmpty() && resp.payload[0] == 1.toByte()
    }

    fun listBundleDirectoryPaged(sharedDirPath: String, offset: Int, limit: Int): String {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_LIST_PAGED,
            LocalAdbBridgeProtocol.encodeStrings(sharedDirPath, offset.toString(), limit.toString()),
            opReadTimeoutMs = 20_000,
        )
        if (resp.status != LocalAdbBridgeProtocol.STATUS_OK) {
            throw IOException(String(resp.payload, Charsets.UTF_8).ifBlank { "Bridge list failed (status=${resp.status})" })
        }
        return String(resp.payload, Charsets.UTF_8)
    }

    fun statBundles(sharedDirPath: String, bundleNames: List<String>): String {
        val args = Array(bundleNames.size + 1) { idx ->
            if (idx == 0) sharedDirPath else bundleNames[idx - 1]
        }
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_STAT_BUNDLES,
            LocalAdbBridgeProtocol.encodeStrings(*args),
            opReadTimeoutMs = 15_000,
        )
        if (resp.status != LocalAdbBridgeProtocol.STATUS_OK) {
            throw IOException(String(resp.payload, Charsets.UTF_8).ifBlank { "Bridge stat failed (status=${resp.status})" })
        }
        return String(resp.payload, Charsets.UTF_8)
    }

    /**
     * 以流式二进制方式直接从桥接进程拉取远端文件并原子落盘至 [target]（常数 64 KiB 内存），
     * 即使目标位于应用私有 `cacheDir` 也能零中转读取。
     */
    fun readFileToLocal(
        remotePath: String,
        target: File,
        checkCancelled: () -> Unit = {},
    ): Boolean = withSocket(LARGE_IO_TIMEOUT_MS) { input, output ->
        LocalAdbBridgeProtocol.writeRequest(
            output,
            token,
            LocalAdbBridgeProtocol.OP_READ_FILE,
            LocalAdbBridgeProtocol.encodeStrings(remotePath),
        )
        val status = input.readByte()
        if (status != LocalAdbBridgeProtocol.STATUS_OK) {
            // Drain optional error payload cleanly
            val errLen = runCatching { input.readInt() }.getOrDefault(0)
            if (errLen in 1..LocalAdbBridgeProtocol.MAX_FRAME_BYTES) {
                runCatching { input.readFully(ByteArray(errLen)) }
            }
            return@withSocket false
        }
        val expectedSize = input.readLong()
        if (expectedSize < 0L) return@withSocket false
        val parent = requireNotNull(target.absoluteFile.parentFile)
        Files.createDirectories(parent.toPath())
        val staged = File.createTempFile(".adb-read-", ".tmp", parent)
        try {
            var remaining = expectedSize
            val buffer = ByteArray(LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES)
            Files.newOutputStream(staged.toPath()).use { fileOut ->
                while (remaining > 0L) {
                    checkCancelled()
                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read < 0) throw IOException("Unexpected EOF while streaming $remotePath ($remaining bytes left)")
                    fileOut.write(buffer, 0, read)
                    remaining -= read
                }
            }
            if (staged.length() != expectedSize) {
                throw IOException("Streamed size mismatch: expected=$expectedSize actual=${staged.length()}")
            }
            checkCancelled()
            try {
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                Files.move(staged.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } finally {
            if (staged.exists()) runCatching { staged.delete() }
        }
    }

    sealed interface RangeOpenResult {
        data class Opened(val session: RemoteRangeSession) : RangeOpenResult
        object Unsupported : RangeOpenResult
        data class Unavailable(val reason: String = "") : RangeOpenResult
    }

    /**
     * 单文件复用一条回环 TCP 长连接的按区间只读会话（附带首段 256 KiB 预取缓冲），
     * 配合 UnityFS 元数据跳过 `.resS` 实现无线调试零拷落盘扫描。
     */
    inner class RemoteRangeSession internal constructor(
        private val remotePath: String,
        val fileSize: Long,
        private val prefetch: ByteArray,
        private var socket: Socket?,
        private var input: DataInputStream?,
        private var output: DataOutputStream?,
    ) : Closeable {
        @Volatile
        private var closed = false

        @Synchronized
        fun readRange(offset: Long, length: Int): ByteArray? {
            if (closed || offset < 0L || length < 0) return null
            if (length == 0 || offset >= fileSize) return ByteArray(0)
            val clampedLen = minOf(length.toLong(), fileSize - offset).toInt()
            if (offset + clampedLen <= prefetch.size.toLong()) {
                val start = offset.toInt()
                return prefetch.copyOfRange(start, start + clampedLen)
            }
            val result = ByteArray(clampedLen)
            var filled = 0
            while (filled < clampedLen) {
                val reqOff = offset + filled
                val reqLen = minOf(clampedLen - filled, LocalAdbBridgeProtocol.MAX_RANGE_READ_BYTES)
                val chunk = fetchChunkWithReconnect(reqOff, reqLen) ?: return null
                if (chunk.isEmpty()) break
                val take = minOf(chunk.size, clampedLen - filled)
                System.arraycopy(chunk, 0, result, filled, take)
                filled += take
            }
            return if (filled == clampedLen) result else result.copyOf(filled)
        }

        private fun fetchChunkWithReconnect(offset: Long, length: Int): ByteArray? {
            for (attempt in 0 until 2) {
                try {
                    ensureConnected()
                    val inp = input ?: return null
                    val out = output ?: return null
                    LocalAdbBridgeProtocol.writeRequest(
                        out,
                        token,
                        LocalAdbBridgeProtocol.OP_READ_FILE_RANGE,
                        LocalAdbBridgeProtocol.encodeStrings(remotePath, offset.toString(), length.toString()),
                    )
                    val resp = LocalAdbBridgeProtocol.readResponse(inp)
                    if (resp.status != LocalAdbBridgeProtocol.STATUS_OK) return null
                    val parsed = decodeRangeResponse(resp.payload) ?: return null
                    return parsed.second
                } catch (_: Exception) {
                    closeSocketOnly()
                    if (attempt == 1) return null
                }
            }
            return null
        }

        private fun ensureConnected() {
            val s = socket
            if (s != null && !s.isClosed && s.isConnected && input != null && output != null) return
            val targetPort = this@LocalAdbBridgeClient.port
            val created = Socket().apply {
                tcpNoDelay = true
                soTimeout = readTimeoutMs
                connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), targetPort), connectTimeoutMs)
            }
            socket = created
            input = DataInputStream(BufferedInputStream(created.getInputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
            output = DataOutputStream(BufferedOutputStream(created.getOutputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
        }

        private fun closeSocketOnly() {
            runCatching { socket?.close() }
            socket = null
            input = null
            output = null
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            closeSocketOnly()
        }
    }

    fun openRangeSession(
        remotePath: String,
        initialPrefetchBytes: Int = RANGE_PREFETCH_BYTES,
    ): RangeOpenResult {
        var socket: Socket? = null
        val targetPort = this.port
        return try {
            socket = Socket().apply {
                tcpNoDelay = true
                soTimeout = readTimeoutMs
                connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), targetPort), connectTimeoutMs)
            }
            val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), LocalAdbBridgeProtocol.STREAM_BUFFER_BYTES))
            val prefetchLen = initialPrefetchBytes.coerceIn(0, LocalAdbBridgeProtocol.MAX_RANGE_READ_BYTES)
            LocalAdbBridgeProtocol.writeRequest(
                out,
                token,
                LocalAdbBridgeProtocol.OP_READ_FILE_RANGE,
                LocalAdbBridgeProtocol.encodeStrings(remotePath, "0", prefetchLen.toString()),
            )
            val resp = LocalAdbBridgeProtocol.readResponse(inp)
            if (resp.status != LocalAdbBridgeProtocol.STATUS_OK) {
                val err = String(resp.payload, Charsets.UTF_8)
                runCatching { socket.close() }
                if (err.startsWith("unknown_op_")) RangeOpenResult.Unsupported else RangeOpenResult.Unavailable("status=${resp.status} err=$err")
            } else {
                val parsed = decodeRangeResponse(resp.payload)
                if (parsed == null) {
                    runCatching { socket.close() }
                    RangeOpenResult.Unavailable("decode_failed len=${resp.payload.size}")
                } else {
                    val (fileSize, prefetch) = parsed
                    RangeOpenResult.Opened(RemoteRangeSession(remotePath, fileSize, prefetch, socket, inp, out))
                }
            }
        } catch (e: Exception) {
            runCatching { socket?.close() }
            RangeOpenResult.Unavailable("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun decodeRangeResponse(payload: ByteArray): Pair<Long, ByteArray>? {
        if (payload.size < 12) return null
        val dis = DataInputStream(ByteArrayInputStream(payload))
        val fileSize = dis.readLong()
        val dataLen = dis.readInt()
        if (fileSize < 0L || dataLen < 0 || dataLen > payload.size - 12) return null
        val data = ByteArray(dataLen)
        if (dataLen > 0) dis.readFully(data)
        return fileSize to data
    }

    fun isPackageRunning(packageName: String): Boolean = runCatching {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_IS_PACKAGE_RUNNING,
            LocalAdbBridgeProtocol.encodeStrings(packageName),
            opReadTimeoutMs = 4_000,
        )
        resp.status == LocalAdbBridgeProtocol.STATUS_OK &&
            resp.payload.isNotEmpty() && resp.payload[0] == 1.toByte()
    }.getOrDefault(false)

    fun forceStopPackage(packageName: String): Boolean = runCatching {
        val resp = callSimple(
            LocalAdbBridgeProtocol.OP_FORCE_STOP_PACKAGE,
            LocalAdbBridgeProtocol.encodeStrings(packageName),
            opReadTimeoutMs = 6_000,
        )
        resp.status == LocalAdbBridgeProtocol.STATUS_OK &&
            resp.payload.isNotEmpty() && resp.payload[0] == 1.toByte()
    }.getOrDefault(false)

    fun shutdown(): Boolean = runCatching {
        val resp = callSimple(LocalAdbBridgeProtocol.OP_SHUTDOWN, opReadTimeoutMs = 1_500)
        resp.status == LocalAdbBridgeProtocol.STATUS_OK
    }.getOrDefault(false)

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 1_500
        const val DEFAULT_READ_TIMEOUT_MS = 15_000
        const val LARGE_IO_TIMEOUT_MS = 120_000
        const val RANGE_PREFETCH_BYTES = 256 * 1024
    }
}
