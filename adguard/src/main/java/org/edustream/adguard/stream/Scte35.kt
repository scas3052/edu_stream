package org.edustream.adguard.stream

import java.util.Base64

/**
 * Minimal SCTE-35 (splice_info_section) decoder: enough to tell "an ad break starts here (and lasts N seconds)"
 * from "the ad break ends here" for splice_insert and time_signal + segmentation descriptors.
 */
object Scte35 {
    data class Info(
        val commandType: Int,
        val outOfNetwork: Boolean?,
        val durationSec: Double?,
        val segmentationTypes: List<Int>,
    ) {
        val isAdStart: Boolean
            get() = if (segmentationTypes.isNotEmpty()) segmentationTypes.any { it in AD_START } else outOfNetwork == true
        val isAdEnd: Boolean
            get() = if (segmentationTypes.isNotEmpty()) segmentationTypes.any { it in AD_END } else outOfNetwork == false
    }

    private val AD_START = setOf(0x22, 0x30, 0x32, 0x34, 0x36, 0x38, 0x3A, 0x3C, 0x3E, 0x44, 0x46)
    private val AD_END = setOf(0x23, 0x31, 0x33, 0x35, 0x37, 0x39, 0x3B, 0x3D, 0x3F, 0x45, 0x47)

    /** Accepts "0xFC..." hex (HLS DATERANGE) or base64 (CUE tags, DASH events). */
    fun fromText(text: String): Info? {
        val s = text.trim().trim('"')
        return try {
            if (s.startsWith("0x") || s.startsWith("0X")) decode(hexToBytes(s.substring(2)))
            else decode(Base64.getDecoder().decode(s))
        } catch (_: Exception) {
            null
        }
    }

    fun decode(b: ByteArray): Info? {
        return try {
            if (b.size < 15 || (b[0].toInt() and 0xFF) != 0xFC) return null
            val r = BitReader(b)
            r.skip(8 + 1 + 1 + 2)
            r.bits(12) // section_length
            r.skip(8) // protocol_version
            val encrypted = r.bits(1)
            r.skip(6 + 33 + 8 + 12)
            val cmdLen = r.bits(12).toInt()
            val cmdType = r.bits(8).toInt()
            if (encrypted == 1L) return Info(cmdType, null, null, emptyList())
            var out: Boolean? = null
            var duration: Double? = null
            if (cmdType == 0x05) {
                r.skip(32)
                val cancel = r.bits(1)
                r.skip(7)
                if (cancel == 0L) {
                    val outFlag = r.bits(1)
                    val program = r.bits(1)
                    val durationFlag = r.bits(1)
                    val immediate = r.bits(1)
                    r.skip(4)
                    out = outFlag == 1L
                    if (program == 1L && immediate == 0L) spliceTime(r)
                    if (program == 0L) {
                        val count = r.bits(8).toInt()
                        repeat(count) {
                            r.skip(8)
                            if (immediate == 0L) spliceTime(r)
                        }
                    }
                    if (durationFlag == 1L) {
                        r.skip(1 + 6)
                        duration = r.bits(33) / 90000.0
                    }
                }
            }
            val types = ArrayList<Int>()
            if (cmdLen != 0xFFF) {
                val desc = 14 + cmdLen
                if (desc + 2 <= b.size - 4) {
                    val loop = ((b[desc].toInt() and 0xFF) shl 8) or (b[desc + 1].toInt() and 0xFF)
                    var p = desc + 2
                    val end = minOf(desc + 2 + loop, b.size - 4)
                    while (p + 2 <= end) {
                        val tag = b[p].toInt() and 0xFF
                        val len = b[p + 1].toInt() and 0xFF
                        if (tag == 0x02 && len >= 9) {
                            val rr = BitReader(b, p + 2)
                            rr.skip(32 + 32)
                            if (rr.bits(1) == 0L) {
                                rr.skip(7)
                                val programSeg = rr.bits(1)
                                val durFlag = rr.bits(1)
                                rr.skip(6)
                                if (programSeg == 0L) {
                                    val n = rr.bits(8).toInt()
                                    repeat(n) { rr.skip(8 + 7 + 33) }
                                }
                                if (durFlag == 1L) {
                                    val d = rr.bits(40) / 90000.0
                                    if (duration == null) duration = d
                                }
                                rr.skip(8)
                                val upidLen = rr.bits(8).toInt()
                                rr.skip(upidLen * 8)
                                types += rr.bits(8).toInt()
                            }
                        }
                        p += 2 + len
                    }
                }
            }
            Info(cmdType, out, duration, types)
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private fun spliceTime(r: BitReader) {
        if (r.bits(1) == 1L) r.skip(6 + 33) else r.skip(7)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        require(clean.length % 2 == 0)
        return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private class BitReader(private val data: ByteArray, bytePos: Int = 0) {
        private var pos = bytePos * 8
        fun bits(n: Int): Long {
            var v = 0L
            repeat(n) {
                val byte = data[pos ushr 3].toInt() and 0xFF
                v = (v shl 1) or ((byte shr (7 - (pos and 7))) and 1).toLong()
                pos++
            }
            return v
        }
        fun skip(n: Int) {
            pos += n
        }
    }
}
