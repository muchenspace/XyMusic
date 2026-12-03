package com.xymusic.app.data.network.dns

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer

object UdpDnsResolver {
    private const val DNS_PORT = 53
    private const val DEFAULT_TIMEOUT_MS = 3_000
    private const val DNS_HEADER_BYTES = 12
    private const val DNS_QUESTION_TRAILER_BYTES = 4
    private const val DNS_ANSWER_HEADER_BYTES = 10
    private const val TYPE_A = 1
    private const val CLASS_IN = 1
    private const val IPV4_ADDRESS_BYTES = 4

    fun resolve(hostname: String, serverIp: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): List<InetAddress> {
        val serverAddr = InetAddress.getByName(serverIp)
        val queryId = nextQueryId()
        val query = buildQuery(hostname, id = queryId)
        DatagramSocket().use { socket ->
            socket.soTimeout = timeoutMs
            val packet = DatagramPacket(query, query.size, serverAddr, DNS_PORT)
            socket.send(packet)

            val buffer = ByteArray(512)
            val response = DatagramPacket(buffer, buffer.size)
            socket.receive(response)

            return parseResponse(buffer, response.length, hostname, expectedId = queryId)
        }
    }

    internal fun buildQuery(hostname: String, id: Short = nextQueryId()): ByteArray {
        val baos = ByteArrayOutputStream()
        val dos = DataOutputStream(baos)

        // 12-byte DNS header
        dos.writeShort(id.toInt())
        dos.writeShort(0x0100) // Standard query with recursion desired (RD=1)
        dos.writeShort(1) // QDCOUNT: 1 question
        dos.writeShort(0) // ANCOUNT: 0
        dos.writeShort(0) // NSCOUNT: 0
        dos.writeShort(0) // ARCOUNT: 0

        // Question: QNAME
        for (label in hostname.split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            dos.writeByte(bytes.size)
            dos.write(bytes)
        }
        dos.writeByte(0) // Root null label

        dos.writeShort(TYPE_A) // QTYPE: A (IPv4)
        dos.writeShort(CLASS_IN) // QCLASS: IN (Internet)

        dos.flush()
        return baos.toByteArray()
    }

    internal fun parseResponse(
        buffer: ByteArray,
        length: Int,
        hostname: String,
        expectedId: Short? = null,
    ): List<InetAddress> {
        if (length < DNS_HEADER_BYTES || length > buffer.size) return emptyList()
        val byteBuffer = ByteBuffer.wrap(buffer, 0, length)
        val responseId = byteBuffer.short
        if (expectedId != null && responseId != expectedId) return emptyList()
        val flags = byteBuffer.short.toInt() and 0xFFFF
        val isResponse = (flags and DNS_QR_RESPONSE_MASK) != 0
        val rcode = flags and DNS_RCODE_MASK
        if (!isResponse || rcode != 0) return emptyList()

        val qdCount = byteBuffer.short.toInt() and 0xFFFF
        val anCount = byteBuffer.short.toInt() and 0xFFFF
        byteBuffer.short // nsCount
        byteBuffer.short // arCount

        // Skip Question section
        for (i in 0 until qdCount) {
            if (!skipName(byteBuffer) || byteBuffer.remaining() < DNS_QUESTION_TRAILER_BYTES) {
                return emptyList()
            }
            byteBuffer.short // qtype
            byteBuffer.short // qclass
        }

        val addresses = mutableListOf<InetAddress>()
        // Parse Answer section
        var answerIndex = 0
        while (answerIndex < anCount && parseAnswerRecord(byteBuffer, hostname, addresses)) {
            answerIndex++
        }

        return addresses
    }

    private fun parseAnswerRecord(
        byteBuffer: ByteBuffer,
        hostname: String,
        addresses: MutableList<InetAddress>,
    ): Boolean {
        if (!skipName(byteBuffer)) return false
        if (byteBuffer.remaining() < DNS_ANSWER_HEADER_BYTES) return false
        val type = byteBuffer.short.toInt() and 0xFFFF
        val clazz = byteBuffer.short.toInt() and 0xFFFF
        byteBuffer.int // ttl
        val rdLength = byteBuffer.short.toInt() and 0xFFFF
        if (byteBuffer.remaining() < rdLength) return false

        if (type == TYPE_A && clazz == CLASS_IN && rdLength == IPV4_ADDRESS_BYTES) {
            val ipBytes = ByteArray(IPV4_ADDRESS_BYTES)
            byteBuffer.get(ipBytes)
            runCatching {
                addresses.add(InetAddress.getByAddress(hostname, ipBytes))
            }
        } else {
            byteBuffer.position(byteBuffer.position() + rdLength)
        }
        return true
    }

    private fun skipName(buffer: ByteBuffer): Boolean {
        var remainingLabels = MAX_NAME_LABELS
        while (buffer.hasRemaining() && remainingLabels > 0) {
            val len = buffer.get().toInt() and 0xFF
            when {
                len == 0 -> return true
                (len and DNS_LABEL_MASK) == DNS_POINTER_TAG -> {
                    // 2-byte compression pointer terminates the name sequence.
                    val hasTargetByte = buffer.hasRemaining()
                    if (hasTargetByte) {
                        buffer.get()
                    }
                    return hasTargetByte
                }
                (len and DNS_LABEL_MASK) != 0 || len > MAX_LABEL_BYTES || len > buffer.remaining() -> return false
                else -> {
                    buffer.position(buffer.position() + len)
                    remainingLabels--
                }
            }
        }
        return false
    }

    private fun nextQueryId(): Short = (1..Short.MAX_VALUE.toInt()).random().toShort()

    private const val DNS_QR_RESPONSE_MASK = 0x8000
    private const val DNS_RCODE_MASK = 0x000F
    private const val DNS_LABEL_MASK = 0xC0
    private const val DNS_POINTER_TAG = 0xC0
    private const val MAX_LABEL_BYTES = 63
    private const val MAX_NAME_LABELS = 128
}
