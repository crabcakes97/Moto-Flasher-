// verify_mtk_image.py — verify an MTK part_hdr_t image with CERT1/CERT2.
//
// Faithful Kotlin port of tools/verify_mtk_image.py (660 lines):
//   * parse part_hdr_t image, CERT1, CERT2
//   * verify CERT1 and CERT2 RSA-PSS signatures
//   * compare CERT2 image-header hash and image hash
//   * skip the device efuse public-key comparison by design and print the key
//
// The Python verifier implements RSA-PSS by hand (MGF1 + EMSA-PSS check +
// raw pow()); this port does the same with java.math.BigInteger.modPow and
// MessageDigest, so it needs no crypto provider and matches the Python
// verdicts byte for byte. Output lines mirror the Python prints exactly
// (same wording, same hex casing) so an in-app log reads like a PC run.
package com.cronch.motoflasher.valproto

import java.math.BigInteger
import java.security.MessageDigest

object ValVerify {
    class VerifyException(message: String) : Exception(message)

    data class VerifyResult(val valid: Boolean, val lines: List<String>)

    private const val PART_MAGIC = 0x58881688L
    private const val EXT_MAGIC = 0x58891689L
    private const val PART_HDR_SIZE = 512

    private const val IMG_TYPE_GROUP_CERT = 0x02L shl 24
    private const val IMG_TYPE_CERT1 = IMG_TYPE_GROUP_CERT or 0x00L
    private const val IMG_TYPE_CERT2 = IMG_TYPE_GROUP_CERT or 0x02L

    private const val OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1"
    private const val OID_IMG_PUBK = "2.16.886.2454.1.2"
    private const val OID_IMG_HASH = "2.16.886.2454.2.1"
    private const val OID_IMG_VER = "2.16.886.2454.2.2"
    private const val OID_SW_ID = "2.16.886.2454.2.3"
    private const val OID_IMG_HDR_HASH = "2.16.886.2454.2.4"
    private const val OID_SEC_LEVEL = "2.16.886.2454.2.9"
    private const val OID_APPLY_SIG = "2.16.886.2454.3.2"

    // ---- part_hdr_t ----

    private data class PartHdr(
        val magic: Long,
        val dsize: Long,
        val name: String,
        val maddr: Long,
        val mode: Long,
        val extMagic: Long,
        val hdrSz: Long,
        val hdrVer: Long,
        val imgType: Long,
        val imgListEnd: Long,
        val alignSz: Long,
        val dsizeExtend: Long,
        val maddrExtend: Long,
    ) {
        fun paddedDataSize(): Long = roundup(dsize, alignSz)
    }

    private fun parsePartHdr(data: ByteArray, off: Int): PartHdr {
        // struct "<II32sIIIIIIIIII" — 80 bytes of fields in the 512-byte header.
        if (off < 0 || off + 80 > data.size) throw VerifyException("truncated part header at 0x${off.toString(16)}")
        val nameRaw = data.copyOfRange(off + 8, off + 40)
        val nameEnd = nameRaw.indexOf(0).let { if (it < 0) 32 else it }
        val name = String(nameRaw, 0, nameEnd, Charsets.ISO_8859_1)
        val hdrSz = ValBytes.u32At(data, off + 52)
        val alignSz = ValBytes.u32At(data, off + 68)
        return PartHdr(
            magic = ValBytes.u32At(data, off),
            dsize = ValBytes.u32At(data, off + 4),
            name = name,
            maddr = ValBytes.u32At(data, off + 40),
            mode = ValBytes.u32At(data, off + 44),
            extMagic = ValBytes.u32At(data, off + 48),
            hdrSz = if (hdrSz == 0L) PART_HDR_SIZE.toLong() else hdrSz,
            hdrVer = ValBytes.u32At(data, off + 56),
            imgType = ValBytes.u32At(data, off + 60),
            imgListEnd = ValBytes.u32At(data, off + 64),
            alignSz = if (alignSz == 0L) 1L else alignSz,
            dsizeExtend = ValBytes.u32At(data, off + 72),
            maddrExtend = ValBytes.u32At(data, off + 76),
        )
    }

    private data class PartEntry(val index: Int, val off: Int, val dataOff: Int, val nextOff: Int, val hdr: PartHdr) {
        val isCert: Boolean get() = (hdr.imgType and 0xFF000000L) == IMG_TYPE_GROUP_CERT
    }

    private fun parsePartEntries(data: ByteArray): List<PartEntry> {
        val entries = mutableListOf<PartEntry>()
        var off = 0
        var idx = 0
        while (off + PART_HDR_SIZE <= data.size) {
            val hdr = parsePartHdr(data, off)
            if (hdr.magic != PART_MAGIC) break
            val dataOff = off + hdr.hdrSz.toInt()
            val nextOff = (off + hdr.hdrSz + hdr.paddedDataSize()).toInt()
            val label = hdr.name.ifEmpty { idx.toString() }
            if (dataOff + hdr.dsize > data.size) throw VerifyException("$label data exceeds file size")
            if (nextOff > data.size) throw VerifyException("$label padded data exceeds file size")
            entries.add(PartEntry(idx, off, dataOff, nextOff, hdr))
            idx++
            off = nextOff
            if (hdr.imgListEnd != 0L) break
        }
        if (entries.isEmpty()) throw VerifyException("no part_hdr_t entries found")
        return entries
    }

    private fun isCert1(entry: PartEntry): Boolean =
        entry.hdr.imgType == IMG_TYPE_CERT1 || entry.hdr.name.lowercase().startsWith("cert1")

    private fun isCert2(entry: PartEntry): Boolean =
        entry.hdr.imgType == IMG_TYPE_CERT2 || entry.hdr.name.lowercase().startsWith("cert2")

    private fun findTargets(
        entries: List<PartEntry>,
        name: String?,
    ): List<Triple<PartEntry, PartEntry, PartEntry>> {
        val targets = mutableListOf<Triple<PartEntry, PartEntry, PartEntry>>()
        var i = 0
        while (i + 2 < entries.size) {
            val target = entries[i]
            val cert1 = entries[i + 1]
            val cert2 = entries[i + 2]
            if (!target.isCert && isCert1(cert1) && isCert2(cert2)) {
                if (name == null || target.hdr.name == name) {
                    targets.add(Triple(target, cert1, cert2))
                }
                i += 3
                continue
            }
            i += 1
        }
        return targets
    }

    private fun entryBlob(data: ByteArray, entry: PartEntry): ByteArray =
        data.copyOfRange(entry.dataOff, entry.dataOff + entry.hdr.dsize.toInt())

    private fun paddedImageData(data: ByteArray, entry: PartEntry): ByteArray {
        val blob = data.copyOfRange(entry.dataOff, entry.dataOff + entry.hdr.dsize.toInt())
        val padLen = (entry.hdr.paddedDataSize() - entry.hdr.dsize).toInt()
        if (padLen < 0) throw VerifyException("padded image size is smaller than dsize")
        return blob + ByteArray(padLen)
    }

    // ---- DER ----

    private class DerNode(
        val data: ByteArray,
        val off: Int,
        val tag: Int,
        val tagClass: Int,
        val constructed: Boolean,
        val tagnum: Int,
        val hdrLen: Int,
        val length: Int,
        val valueOff: Int,
        val end: Int,
        val parent: DerNode?,
    ) {
        var children: List<DerNode>? = null
        val value: ByteArray get() = data.copyOfRange(valueOff, end)
        val full: ByteArray get() = data.copyOfRange(off, end)
    }

    private fun decodeOid(raw: ByteArray): String {
        if (raw.isEmpty()) return ""
        val first = raw[0].toInt() and 0xFF
        val parts = mutableListOf((first / 40).toString(), (first % 40).toString())
        var value = 0L
        for (i in 1 until raw.size) {
            val b = raw[i].toInt() and 0xFF
            value = (value shl 7) or (b and 0x7F).toLong()
            if ((b and 0x80) == 0) {
                parts.add(value.toString())
                value = 0
            }
        }
        return parts.joinToString(".")
    }

    /** Returns (length, length-field byte count). */
    private fun readLen(data: ByteArray, off: Int): Pair<Int, Int> {
        if (off >= data.size) throw VerifyException("truncated DER length")
        val first = data[off].toInt() and 0xFF
        if (first < 0x80) return first to 1
        val count = first and 0x7F
        if (count == 0) throw VerifyException("indefinite DER length is not supported")
        if (off + 1 + count > data.size) throw VerifyException("truncated DER long length")
        var value = 0L
        for (i in 0 until count) value = (value shl 8) or (data[off + 1 + i].toLong() and 0xFF)
        if (value > Int.MAX_VALUE) throw VerifyException("DER length too large")
        return value.toInt() to (1 + count)
    }

    /** Returns (tag byte, tag class, constructed, tag number, tag byte count). */
    private fun readTag(data: ByteArray, off: Int): IntArray {
        if (off >= data.size) throw VerifyException("truncated DER tag")
        val first = data[off].toInt() and 0xFF
        val tagClass = (first and 0xC0) shr 6
        val constructed = if ((first and 0x20) != 0) 1 else 0
        var tagnum = first and 0x1F
        var pos = off + 1
        if (tagnum == 0x1F) {
            tagnum = 0
            while (true) {
                if (pos >= data.size) throw VerifyException("truncated DER long tag")
                val byte = data[pos].toInt() and 0xFF
                tagnum = (tagnum shl 7) or (byte and 0x7F)
                pos++
                if ((byte and 0x80) == 0) break
            }
        }
        return intArrayOf(first, tagClass, constructed, tagnum, pos - off)
    }

    private fun parseDerNodes(
        data: ByteArray,
        start: Int = 0,
        end: Int = data.size,
        parent: DerNode? = null,
    ): List<DerNode> {
        val out = mutableListOf<DerNode>()
        var off = start
        while (off < end) {
            val (tag, tagClass, constructedInt, tagnum, tagLen) = readTag(data, off)
            val constructed = constructedInt != 0
            val (length, lenLen) = readLen(data, off + tagLen)
            val hdrLen = tagLen + lenLen
            val valueOff = off + hdrLen
            val nodeEnd = valueOff + length
            if (nodeEnd > end) throw VerifyException("truncated DER value at 0x${off.toString(16)}")
            val node = DerNode(data, off, tag, tagClass, constructed, tagnum, hdrLen, length, valueOff, nodeEnd, parent)
            if (constructed) {
                node.children = parseDerNodes(data, valueOff, nodeEnd, node)
            }
            out.add(node)
            off = nodeEnd
        }
        return out
    }

    private fun walk(nodes: List<DerNode>): Sequence<DerNode> = sequence {
        for (node in nodes) {
            yield(node)
            node.children?.let { yieldAll(walk(it)) }
        }
    }

    private fun nodeOid(node: DerNode): String? =
        if (node.tagClass == 0 && node.tagnum == 6 && !node.constructed) decodeOid(node.value) else null

    private fun firstTopSequence(nodes: List<DerNode>): DerNode =
        nodes.firstOrNull { it.tag == 0x30 } ?: throw VerifyException("no X.509 certificate SEQUENCE found")

    private fun findOidNodes(nodes: List<DerNode>, oid: String): List<DerNode> =
        walk(nodes).filter { nodeOid(it) == oid }.toList()

    private fun nextSibling(node: DerNode): DerNode? {
        val siblings = node.parent?.children ?: return null
        val idx = siblings.indexOfFirst { it === node }
        return if (idx >= 0 && idx + 1 < siblings.size) siblings[idx + 1] else null
    }

    private fun findOidSibling(nodes: List<DerNode>, oid: String, tag: Int? = null): DerNode? {
        for (oidNode in findOidNodes(nodes, oid)) {
            val sibling = nextSibling(oidNode) ?: continue
            if (tag == null || sibling.tag == tag) return sibling
        }
        return null
    }

    private fun derIntValue(node: DerNode): ByteArray {
        if (node.tag != 0x02) throw VerifyException("expected INTEGER, got tag 0x${"%02x".format(node.tag)}")
        val value = node.value
        return if (value.size >= 2 && value[0].toInt() == 0 && (value[1].toInt() and 0x80) != 0) {
            value.copyOfRange(1, value.size)
        } else {
            value
        }
    }

    private fun derIntU32(node: DerNode): Long {
        val value = derIntValue(node)
        if (value.size > 4) throw VerifyException("INTEGER is too large for u32")
        var v = 0L
        for (b in value) v = (v shl 8) or (b.toLong() and 0xFF)
        return v
    }

    private fun bitStringValue(node: DerNode): ByteArray {
        if (node.tag != 0x03) throw VerifyException("expected BIT STRING, got tag 0x${"%02x".format(node.tag)}")
        val value = node.value
        if (value.isEmpty()) throw VerifyException("empty BIT STRING")
        if (value[0].toInt() != 0) throw VerifyException("BIT STRING with unused bits is not supported")
        return value.copyOfRange(1, value.size)
    }

    // ---- RSA keys / certs ----

    private data class RsaPubKey(val n: ByteArray, val e: ByteArray) {
        val bits: Int get() = n.size * 8
        val exponent: BigInteger get() = BigInteger(1, e)
        val modulusInt: BigInteger get() = BigInteger(1, n)
        fun sameAs(other: RsaPubKey): Boolean = n.contentEquals(other.n) && e.contentEquals(other.e)
    }

    private data class CertInfo(
        val root: DerNode,
        val tbs: DerNode,
        val signature: ByteArray,
        val publicKey: RsaPubKey,
        val secLevel: Long,
    ) {
        val hashName: String get() = hashNameForSecLevel(secLevel)
        val hashSize: Int get() = MessageDigest.getInstance(jcaHashName(hashName)).digestLength
    }

    private fun parseRsaPublicKeyFromSpki(spki: DerNode): RsaPubKey {
        if (spki.tag != 0x30 || spki.children.isNullOrEmpty()) throw VerifyException("public key is not a SEQUENCE")
        val bitNode = spki.children!!.firstOrNull { it.tag == 0x03 }
            ?: throw VerifyException("SPKI BIT STRING not found")
        val rsaDer = bitStringValue(bitNode)
        val rsaRoot = firstTopSequence(parseDerNodes(rsaDer))
        val kids = rsaRoot.children
        if (kids.isNullOrEmpty() || kids.size < 2) throw VerifyException("RSA public key SEQUENCE is incomplete")
        val n = derIntValue(kids[0])
        val e = derIntValue(kids[1])
        if (n.size !in intArrayOf(256, 384, 512)) throw VerifyException("unsupported RSA modulus size: ${n.size}")
        return RsaPubKey(n, e)
    }

    private fun findFirstRsaPublicKey(nodes: List<DerNode>): RsaPubKey {
        for (oidNode in findOidNodes(nodes, OID_RSA_ENCRYPTION)) {
            val algSeq = oidNode.parent ?: continue
            val spki = algSeq.parent ?: continue
            if (spki.tag != 0x30 || spki.children.isNullOrEmpty()) continue
            if (spki.children!!.any { it.tag == 0x03 }) return parseRsaPublicKeyFromSpki(spki)
        }
        throw VerifyException("RSA public key not found")
    }

    private fun findImagePublicKey(nodes: List<DerNode>): RsaPubKey {
        val spki = findOidSibling(nodes, OID_IMG_PUBK, 0x30)
            ?: throw VerifyException("CERT1 image public key OID not found")
        return parseRsaPublicKeyFromSpki(spki)
    }

    private fun findIntByOid(nodes: List<DerNode>, oid: String, default: Long? = null): Long {
        val node = findOidSibling(nodes, oid, 0x02)
        if (node == null) {
            if (default != null) return default
            throw VerifyException("OID $oid INTEGER not found")
        }
        return derIntU32(node)
    }

    private fun findBitStringByOid(nodes: List<DerNode>, oid: String): ByteArray {
        val node = findOidSibling(nodes, oid, 0x03)
            ?: throw VerifyException("OID $oid BIT STRING not found")
        return bitStringValue(node)
    }

    private fun parseCert(certBlob: ByteArray): CertInfo {
        val nodes = parseDerNodes(certBlob)
        val root = firstTopSequence(nodes)
        val kids = root.children
        if (kids.isNullOrEmpty() || kids.size < 3) throw VerifyException("certificate SEQUENCE is incomplete")
        val tbs = kids[0]
        val signature = bitStringValue(kids[2])
        val secLevel = findIntByOid(nodes, OID_SEC_LEVEL, default = 0) and 0xF
        val publicKey = findFirstRsaPublicKey(nodes)
        return CertInfo(root, tbs, signature, publicKey, secLevel)
    }

    // ---- hashing / RSA-PSS (hand-rolled, mirrors the Python) ----

    private fun roundup(value: Long, align: Long): Long {
        if (align <= 0) return value
        return (value + align - 1) and (align - 1).inv()
    }

    private fun hashNameForSecLevel(secLevel: Long): String = when (secLevel) {
        0L -> "sha256"
        1L, 2L -> "sha384"
        else -> throw VerifyException("unsupported sec_level: $secLevel")
    }

    private fun jcaHashName(hashName: String): String = when (hashName) {
        "sha256" -> "SHA-256"
        "sha384" -> "SHA-384"
        else -> throw VerifyException("unsupported hash: $hashName")
    }

    private fun hashData(data: ByteArray, secLevel: Long): ByteArray =
        MessageDigest.getInstance(jcaHashName(hashNameForSecLevel(secLevel))).digest(data)

    private fun mgf1(seed: ByteArray, length: Int, hashName: String): ByteArray {
        val out = mutableListOf<Byte>()
        var counter = 0
        while (out.size < length) {
            val md = MessageDigest.getInstance(jcaHashName(hashName))
            md.update(seed)
            md.update(byteArrayOf(
                (counter ushr 24).toByte(), (counter ushr 16).toByte(),
                (counter ushr 8).toByte(), counter.toByte(),
            ))
            out.addAll(md.digest().toList())
            counter++
        }
        return out.take(length).toByteArray()
    }

    private fun pssVerifyDigest(
        digest: ByteArray,
        encoded: ByteArray,
        hashName: String,
        emBits: Int,
        saltLen: Int? = null,
    ): Boolean {
        val hLen = MessageDigest.getInstance(jcaHashName(hashName)).digestLength
        val salt = saltLen ?: hLen
        val emLen = (emBits + 7) / 8
        if (encoded.size != emLen || emLen < hLen + salt + 2) return false
        if ((encoded[encoded.size - 1].toInt() and 0xFF) != 0xBC) return false

        val maskedDb = encoded.copyOfRange(0, emLen - hLen - 1)
        val hVal = encoded.copyOfRange(emLen - hLen - 1, emLen - 1)
        val unused = 8 * emLen - emBits
        if (unused > 0 && ((maskedDb[0].toInt() and 0xFF) and (0xFF shl (8 - unused))) != 0) return false

        val dbMask = mgf1(hVal, maskedDb.size, hashName)
        val db = ByteArray(maskedDb.size) { i -> ((maskedDb[i].toInt() and 0xFF) xor (dbMask[i].toInt() and 0xFF)).toByte() }
        if (unused > 0) {
            db[0] = ((db[0].toInt() and 0xFF) and (0xFF ushr unused)).toByte()
        }

        val psLen = emLen - hLen - salt - 2
        for (i in 0 until psLen) {
            if (db[i].toInt() != 0) return false
        }
        if ((db[psLen].toInt() and 0xFF) != 1) return false

        val saltBytes = if (salt > 0) db.copyOfRange(db.size - salt, db.size) else ByteArray(0)
        val md = MessageDigest.getInstance(jcaHashName(hashName))
        md.update(ByteArray(8))
        md.update(digest)
        md.update(saltBytes)
        return md.digest().contentEquals(hVal)
    }

    private fun bigIntToFixedBytes(v: BigInteger, len: Int): ByteArray {
        val raw = v.toByteArray()
        val out = ByteArray(len)
        val count = minOf(raw.size, len)
        raw.copyInto(out, len - count, raw.size - count, raw.size)
        return out
    }

    private fun rsaPssVerify(data: ByteArray, signature: ByteArray, pub: RsaPubKey, hashName: String): Boolean {
        if (signature.size != pub.n.size) return false
        val digest = MessageDigest.getInstance(jcaHashName(hashName)).digest(data)
        val sigInt = BigInteger(1, signature)
        val mod = pub.modulusInt
        if (sigInt >= mod) return false
        val encoded = bigIntToFixedBytes(sigInt.modPow(pub.exponent, mod), pub.n.size)
        val candidates = mutableListOf<Int>()
        for (bits in intArrayOf(mod.bitLength() - 1, pub.n.size * 8 - 1, pub.n.size * 8)) {
            if (bits > 0 && bits !in candidates) candidates.add(bits)
        }
        return candidates.any { pssVerifyDigest(digest, encoded, hashName, it) }
    }

    // ---- output / verify ----

    private fun hexBlock(data: ByteArray, width: Int = 32): List<String> {
        val lines = mutableListOf<String>()
        var off = 0
        while (off < data.size) {
            lines.add(data.copyOfRange(off, minOf(off + width, data.size)).hex())
            off += width
        }
        return lines
    }

    private fun printPubkey(lines: MutableList<String>, label: String, pub: RsaPubKey) {
        lines.add("$label:")
        lines.add("  bits     : ${pub.bits}")
        lines.add("  exponent : 0x${pub.exponent.toString(16)}")
        lines.add("  modulus  :")
        for (line in hexBlock(pub.n)) lines.add("    $line")
    }

    private fun compareDigest(lines: MutableList<String>, label: String, expected: ByteArray, actual: ByteArray): Boolean {
        val ok = expected.contentEquals(actual)
        lines.add("$label: ${if (ok) "OK" else "FAIL"}")
        lines.add("  cert : ${expected.hex()}")
        lines.add("  calc : ${actual.hex()}")
        return ok
    }

    private fun verifyOne(
        data: ByteArray,
        target: PartEntry,
        cert1Entry: PartEntry,
        cert2Entry: PartEntry,
        lines: MutableList<String>,
    ): Boolean {
        lines.add("Image: ${target.hdr.name} @ 0x${target.off.toString(16)}")
        lines.add("  image size : ${target.hdr.dsize} (padded ${target.hdr.paddedDataSize()})")
        lines.add("  cert1      : 0x${cert1Entry.off.toString(16)}, size ${cert1Entry.hdr.dsize}")
        lines.add("  cert2      : 0x${cert2Entry.off.toString(16)}, size ${cert2Entry.hdr.dsize}")

        if (cert1Entry.hdr.magic != PART_MAGIC || cert1Entry.hdr.extMagic != EXT_MAGIC) {
            throw VerifyException("CERT1 part header magic is invalid")
        }
        if (cert2Entry.hdr.magic != PART_MAGIC || cert2Entry.hdr.extMagic != EXT_MAGIC) {
            throw VerifyException("CERT2 part header magic is invalid")
        }
        if (cert1Entry.hdr.imgType != IMG_TYPE_CERT1) {
            throw VerifyException("CERT1 img_type is 0x${"%08x".format(cert1Entry.hdr.imgType)}, expected 0x${"%08x".format(IMG_TYPE_CERT1)}")
        }
        if (cert2Entry.hdr.imgType != IMG_TYPE_CERT2) {
            throw VerifyException("CERT2 img_type is 0x${"%08x".format(cert2Entry.hdr.imgType)}, expected 0x${"%08x".format(IMG_TYPE_CERT2)}")
        }

        val cert1Blob = entryBlob(data, cert1Entry)
        val cert2Blob = entryBlob(data, cert2Entry)
        val cert1Nodes = parseDerNodes(cert1Blob)
        val cert2Nodes = parseDerNodes(cert2Blob)
        val cert1 = parseCert(cert1Blob)
        val cert2 = parseCert(cert2Blob)

        lines.add("sec_level: ${cert1.secLevel} (${cert1.hashName})")
        if (cert2.secLevel != cert1.secLevel) {
            throw VerifyException("CERT2 sec_level ${cert2.secLevel} does not match CERT1 ${cert1.secLevel}")
        }

        printPubkey(lines, "CERT1 root public key (efuse compare skipped)", cert1.publicKey)
        val cert1SigOk = rsaPssVerify(cert1.tbs.full, cert1.signature, cert1.publicKey, cert1.hashName)
        lines.add("CERT1 signature: ${if (cert1SigOk) "OK" else "FAIL"}")

        val imagePub = findImagePublicKey(cert1Nodes)
        printPubkey(lines, "CERT1 image public key", imagePub)
        printPubkey(lines, "CERT2 public key", cert2.publicKey)
        val pubMatchOk = cert2.publicKey.sameAs(imagePub)
        lines.add("CERT2 public key matches CERT1 image key: ${if (pubMatchOk) "OK" else "FAIL"}")

        val cert2SigOk = rsaPssVerify(cert2.tbs.full, cert2.signature, cert2.publicKey, cert2.hashName)
        lines.add("CERT2 signature: ${if (cert2SigOk) "OK" else "FAIL"}")

        val hdrHash = findBitStringByOid(cert2Nodes, OID_IMG_HDR_HASH)
        val imgHash = findBitStringByOid(cert2Nodes, OID_IMG_HASH)
        val hashLen = cert1.hashSize
        if (hdrHash.size != hashLen) {
            throw VerifyException("CERT2 header hash length ${hdrHash.size} does not match $hashLen")
        }
        if (imgHash.size != hashLen) {
            throw VerifyException("CERT2 image hash length ${imgHash.size} does not match $hashLen")
        }

        val targetHeader = data.copyOfRange(target.off, target.off + target.hdr.hdrSz.toInt())
        val calcHdrHash = hashData(targetHeader, cert1.secLevel)
        val headerHashOk = compareDigest(lines, "Image header hash", hdrHash, calcHdrHash)

        val calcImgHash = hashData(paddedImageData(data, target), cert1.secLevel)
        val imageHashOk = compareDigest(lines, "Image data hash", imgHash, calcImgHash)

        val swId = findIntByOid(cert1Nodes, OID_SW_ID, default = 0)
        val imgVer = findIntByOid(cert2Nodes, OID_IMG_VER, default = 0)
        val applySig = findIntByOid(cert2Nodes, OID_APPLY_SIG, default = 0)
        lines.add("CERT1 sw_id: 0x${swId.toString(16)}")
        lines.add("CERT2 img_ver: $imgVer")
        lines.add("CERT2 apply_sig: $applySig")
        lines.add("Trusted root check: skipped (requested: print public key only, no efuse comparison)")

        val ok = cert1SigOk && pubMatchOk && cert2SigOk && headerHashOk && imageHashOk
        lines.add(if (ok) "Result: VALID" else "Result: INVALID")
        return ok
    }

    /**
     * Port of verify_mtk_image.py main(): verify the first signed target
     * (or only [name]'s, or every target when [all] is set). Never throws —
     * a parse/verify error becomes a final "error: ..." line and
     * valid=false, mirroring the Python exit-1 path.
     */
    fun verify(data: ByteArray, name: String? = null, all: Boolean = false): VerifyResult {
        val lines = mutableListOf<String>()
        return try {
            val entries = parsePartEntries(data)
            val targets = findTargets(entries, name)
            if (targets.isEmpty()) {
                val wanted = if (name != null) " named '$name'" else ""
                throw VerifyException("no signed target$wanted with following CERT1/CERT2 found")
            }
            val selected = if (all) targets else targets.take(1)
            var allOk = true
            for ((idx, triple) in selected.withIndex()) {
                if (idx > 0) lines.add("")
                val ok = verifyOne(data, triple.first, triple.second, triple.third, lines)
                allOk = ok && allOk
            }
            VerifyResult(allOk, lines)
        } catch (e: VerifyException) {
            lines.add("error: ${e.message}")
            VerifyResult(false, lines)
        } catch (e: Exception) {
            lines.add("error: ${e.message}")
            VerifyResult(false, lines)
        }
    }
}
