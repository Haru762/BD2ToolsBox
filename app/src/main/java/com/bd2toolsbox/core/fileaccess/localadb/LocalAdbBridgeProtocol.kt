package com.bd2toolsbox.core.fileaccess.localadb

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 本机 `app_process` 桥接进程（uid=2000）与 App 进程间的回环 TCP 二进制协议。
 *
 * 设计约束：
 * - 严格绑定 `127.0.0.1` 临时端口；
 * - 每个请求必须携带启动时经 stdin 下发的 256-bit 随机令牌（常时间比对，避免明文命令行参数泄漏）；
 * - 全部文件操作均受 [LocalAdbBridgePolicy] 路径白名单约束，仅允许操作游戏资源目录与应用自身暂存/缓存目录；
 * - [OP_READ_FILE] 走流式原始字节传输，读取百 MB 级 bundle 仅占常数 64 KiB 内存。
 */
internal object LocalAdbBridgeProtocol {
    const val MAGIC: Int = 0x42443242 // "BD2B"
    const val PROTOCOL_VERSION: Short = 1
    const val MAX_FRAME_BYTES: Int = 16 * 1024 * 1024
    const val STREAM_BUFFER_BYTES: Int = 64 * 1024

    const val READY_PREFIX: String = "BD2_BRIDGE_READY "

    // OpCodes
    const val OP_PING: Byte = 1
    const val OP_PROCESS_UID: Byte = 2
    const val OP_LAST_ERROR: Byte = 3
    const val OP_DRAIN_LOGS: Byte = 4
    const val OP_CAN_WRITE: Byte = 5
    const val OP_COPY_FILE: Byte = 6
    const val OP_COPY_DIR: Byte = 7
    const val OP_LIST_PAGED: Byte = 8
    const val OP_STAT_BUNDLES: Byte = 9
    const val OP_READ_FILE: Byte = 10
    const val OP_IS_PACKAGE_RUNNING: Byte = 11
    const val OP_FORCE_STOP_PACKAGE: Byte = 12
    const val OP_READ_FILE_RANGE: Byte = 13
    const val OP_SHUTDOWN: Byte = 127

    const val MAX_RANGE_READ_BYTES: Int = 4 * 1024 * 1024

    // Response status codes
    const val STATUS_OK: Byte = 0
    const val STATUS_ERROR: Byte = 1
    const val STATUS_AUTH_FAILED: Byte = 2

    data class Request(
        val protocolVersion: Short,
        val token: String,
        val opCode: Byte,
        val payload: ByteArray,
    )

    data class Response(
        val status: Byte,
        val payload: ByteArray,
    )

    data class ReadyLine(
        val port: Int,
        val uid: Int,
        val pid: Int,
        val protocolVersion: Int,
    )

    fun writeRequest(
        out: DataOutputStream,
        token: String,
        opCode: Byte,
        payload: ByteArray = ByteArray(0),
    ) {
        val tokenBytes = token.toByteArray(Charsets.UTF_8)
        out.writeInt(MAGIC)
        out.writeShort(PROTOCOL_VERSION.toInt())
        out.writeShort(tokenBytes.size)
        out.write(tokenBytes)
        out.writeByte(opCode.toInt())
        out.writeInt(payload.size)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    fun readRequest(input: DataInputStream): Request {
        val magic = input.readInt()
        if (magic != MAGIC) throw IOException("Invalid bridge magic: 0x${magic.toString(16)}")
        val version = input.readShort()
        val tokenLen = input.readUnsignedShort()
        if (tokenLen > 512) throw IOException("Bridge token too long: $tokenLen")
        val tokenBytes = ByteArray(tokenLen)
        input.readFully(tokenBytes)
        val opCode = input.readByte()
        val payloadLen = input.readInt()
        if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) {
            throw IOException("Invalid request payload length: $payloadLen")
        }
        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) input.readFully(payload)
        return Request(version, String(tokenBytes, Charsets.UTF_8), opCode, payload)
    }

    fun writeResponse(out: DataOutputStream, status: Byte, payload: ByteArray = ByteArray(0)) {
        out.writeByte(status.toInt())
        out.writeInt(payload.size)
        if (payload.isNotEmpty()) out.write(payload)
        out.flush()
    }

    fun readResponse(input: DataInputStream): Response {
        val status = input.readByte()
        val payloadLen = input.readInt()
        if (payloadLen < 0 || payloadLen > MAX_FRAME_BYTES) {
            throw IOException("Invalid response payload length: $payloadLen")
        }
        val payload = ByteArray(payloadLen)
        if (payloadLen > 0) input.readFully(payload)
        return Response(status, payload)
    }

    fun constantTimeTokenEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8)
        )

    fun formatReadyLine(port: Int, uid: Int, pid: Int, protocolVersion: Int = PROTOCOL_VERSION.toInt()): String =
        "${READY_PREFIX}port=$port uid=$uid pid=$pid proto=$protocolVersion"

    fun parseReadyLine(line: String): ReadyLine? {
        val trimmed = line.trim()
        val start = trimmed.indexOf(READY_PREFIX)
        if (start < 0) return null
        val kv = trimmed.substring(start + READY_PREFIX.length)
            .split(Regex("\\s+"))
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }
            .toMap()
        val port = kv["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val uid = kv["uid"]?.toIntOrNull() ?: return null
        val pid = kv["pid"]?.toIntOrNull() ?: return null
        val proto = kv["proto"]?.toIntOrNull() ?: return null
        return ReadyLine(port = port, uid = uid, pid = pid, protocolVersion = proto)
    }

    fun encodeStrings(vararg values: String): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        val dos = DataOutputStream(baos)
        dos.writeInt(values.size)
        for (v in values) {
            val bytes = v.toByteArray(Charsets.UTF_8)
            dos.writeInt(bytes.size)
            dos.write(bytes)
        }
        dos.flush()
        return baos.toByteArray()
    }

    fun decodeStrings(payload: ByteArray): List<String> {
        val dis = DataInputStream(java.io.ByteArrayInputStream(payload))
        val count = dis.readInt()
        if (count < 0 || count > 100_000) throw IOException("Invalid string list count: $count")
        val list = ArrayList<String>(count)
        repeat(count) {
            val len = dis.readInt()
            if (len < 0 || len > MAX_FRAME_BYTES) throw IOException("Invalid string length: $len")
            val bytes = ByteArray(len)
            try {
                dis.readFully(bytes)
            } catch (e: EOFException) {
                throw IOException("Truncated string payload", e)
            }
            list.add(String(bytes, Charsets.UTF_8))
        }
        return list
    }
}

/**
 * 桥接侧安全边界：只允许访问游戏目录、本应用外置目录与导出暂存目录，
 * 禁止桥接进程被滥用来读取或修改设备上的任意无关路径，且强制停止包名严格限定为《棕色尘埃2》。
 */
internal object LocalAdbBridgePolicy {
    const val GAME_PACKAGE: String = "com.neowizgames.game.browndust2"
    const val APP_PACKAGE: String = "com.bd2toolsbox"

    private val ALLOWED_ROOT_PREFIXES = listOf(
        "/storage/emulated/0/Android/data/$GAME_PACKAGE",
        "/sdcard/Android/data/$GAME_PACKAGE",
        "/storage/emulated/0/Android/data/$APP_PACKAGE",
        "/sdcard/Android/data/$APP_PACKAGE",
        "/storage/emulated/0/Download/Shared",
        "/sdcard/Download/Shared",
    )

    fun isAllowedPath(rawPath: String?, extraAllowedRoots: List<String> = emptyList()): Boolean {
        if (rawPath.isNullOrBlank()) return false
        val normalized = normalizeLexicalPath(rawPath) ?: return false
        val roots = if (extraAllowedRoots.isEmpty()) ALLOWED_ROOT_PREFIXES else ALLOWED_ROOT_PREFIXES + extraAllowedRoots
        return roots.any { root ->
            val normRoot = normalizeLexicalPath(root) ?: return@any false
            normalized == normRoot || normalized.startsWith("$normRoot/")
        }
    }

    fun isAllowedForceStopPackage(packageName: String?): Boolean =
        packageName == GAME_PACKAGE

    fun isValidPackageName(packageName: String?): Boolean =
        !packageName.isNullOrBlank() && Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(packageName)

    internal fun normalizeLexicalPath(rawPath: String): String? {
        if (rawPath.contains('\u0000')) return null
        val replaced = rawPath.replace('\\', '/')
        if (!replaced.startsWith("/")) return null
        val segments = ArrayDeque<String>()
        for (part in replaced.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isEmpty()) return null else segments.removeLast()
                else -> segments.addLast(part)
            }
        }
        val joined = "/" + segments.joinToString("/")
        // Also collapse via File.toPath().normalize() semantics consistently
        return if (joined.length > 1) joined.trimEnd('/') else joined
    }
}
